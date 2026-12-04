# Daggerheart automation v2 schema reference

This is the normative technical reference for the isolated v2 schema foundation. It defines catalog
shapes, validation and conversion semantics for tasks that consume or produce v2 automation data.
It does not mean that v2 is wired into the live catalog loaders. Task G1 adds an Online Play batch
endpoint and browser commit helper; task D1 renders v2 sources on the sheet and builds roll events
([Sheet UI surfaces](#sheet-ui-surfaces)), but the two are not connected yet.
Backlog task A2 completes the schema foundation and defines incremental v1/v2 coexistence; task B
adds the persisted generic state described under [Persisted automation state](#persisted-automation-state);
task C adds the isolated workflow runtime and sheet dispatch described under [Runtime](#runtime).
D1 adds generic sheet UI surfaces with an injected commit callback; G1 supplies the host batch
endpoint and browser commit helper; task F connects them.
The product-level design decisions and dependency-ordered backlog remain in
[`AUTOMATION_V2.md`](AUTOMATION_V2.md).

## Contract

### Artifacts and load boundary

- `src\main\resources\daggerheart\automation-v2.schema.json` is the shared Draft 2020-12 structural schema, also available as a Java classpath resource. `web\src\automation-v2\schema.ts` fixes the matching TypeScript types. There is no Java validator/converter or change to a live catalog endpoint in this foundation.
- `loadCatalog(input, options?)` in `web\src\automation-v2\catalog.ts` accepts JSON text or a parsed JSON value. It converts supported version-1 input, validates version-2 input, and returns an independent version-2 document. Missing, string-valued and unsupported versions fail; no version is guessed. `convertV1Catalog` accepts only version 1; `validateCatalog` accepts only version 2 and validates without mutating its argument.
- JSON text loading rejects duplicate keys, including escaped spellings of the same key. Errors throw `CatalogValidationError` with `diagnostics[] {path, code, message, category?, entryId?, entryName?}`. `path` is an RFC 6901 JSON Pointer; expression errors additionally identify a 1-based column. No coercion, automatic defaults, dropped properties or partial converted result are returned.
- The envelope is `{format: "dmmap-daggerheart", version: 2, category, label?, entries, templates?}`. Categories remain the nine existing categories; subclasses remain entries in `classes`. Entry `id` and `name`, nested `features[]`/`spells[]` names, and all their explicit `automation` positions are checked.
- Automation, steps, triggers, templates, expressions and handler signatures are closed shapes: unknown fields are errors. Non-automation catalog/entry metadata remains opaque JSON and is preserved, including artwork, category statistics, legacy `_catalogFeatureId` identities and `_editorOriginal` snapshots written by the removed catalog editor. Arbitrary metadata containing an `automation` key is **not** an executable source. This schema is not a replacement for all category-specific content validation.
- v2 sources run only through the task C runtime ([Runtime](#runtime)); D1's sheet surfaces ([Sheet UI surfaces](#sheet-ui-surfaces)) hand staged results to an injected commit callback, while host commits use the G1 batch contract below. Saved generic state is described under [Persisted automation state](#persisted-automation-state); the legacy catalog editor has been removed (task E).

### Incremental v1/v2 coexistence

> **Status after task M.** Coexistence was the migration mechanism. Every maintained envelope is now `version: 2`; a
> version-1 envelope can only come from an external catalog and is converted on load (see the status note under
> [Live catalog loading](#live-catalog-loading-r1)).

The envelope version identifies the catalog migration boundary; automation is discriminated per
explicit source. An automation object with its own `rules` property is v2. Any other automation
object—including `{}`—is v1. A v1 envelope may therefore contain already-migrated v2 source blocks
beside unconverted v1 blocks. `loadCatalogSources(input, options?)` converts each v1 source it can,
validates the resulting v2 blocks together, and returns `{catalog, sources, legacy}`. Each source
report has its JSON Pointer and `converted`, `v2` or `legacy` status. Each `legacy` item retains the
verbatim v1 automation, its diagnostics, unsupported field paths and owning backlog tasks. Its
automation is omitted from the partial v2 `catalog`, so callers must not mistake that catalog for a
complete runtime-ready migration.

`loadCatalog` is the strict convenience API: it returns a v2 envelope only if every v1 source
converts; otherwise it throws the collected diagnostics. `version: 2` catalogs may contain only v2
sources; a source without `rules` fails with diagnostic code `v1-source`. A v2 source that also
contains any legacy fields fails the closed v2 shape check. The envelope becomes version 2 only
after the final source has migrated. Task C's runtime runs v2 sources on a sheet beside v1 sources
(see [Runtime](#runtime)), D1's sheet surfaces render them, and F1 commits their results through
the G1 batch path.

### Live catalog loading (R1)

> **Status after task M.** This section records the R1 mixed loader. Since M2/M3 the maintained catalogs are `version: 2`,
> `engine.ts` and every other v1 interpreter are gone. A v1 row of a saved sheet that no catalog names is converted when it
> loads (Q1). Task M5: the catalog files the host serves are **not** converted on load (`fetchCompendiumCategory` loads them
> with `convert: false`), because the host runs only the catalog's own copy and would refuse a v1 entry the browser had
> converted; a v1 catalog source runs nowhere on either side and reports `v1-source` with `V1_CATALOG_SOURCE` until the DM
> runs the one-time data migration, which converts it (`loadCompendiumFile` still converts by default for the migration,
> Customize copies and stored copies). A source that cannot convert is kept verbatim, **runs nowhere** and reports a `v1-source`
> diagnostic (the sheet row shows `UNCONVERTED_AUTOMATION`; the host throws `SourceAutomation.legacyProblem`). The "routing", "no on-load conversion"
> and "v1 engine" statements below describe R1 and no longer apply. User-facing description:
> [Old (version-1) catalogs and saved data](DAGGERHEART_DATA.md#old-version-1-catalogs-and-saved-data).

Since task R1 the browser reads every compendium category through the mixed loader:
`fetchCompendiumCategory` (`web\src\daggerheart\compendium.ts`) passes each downloaded file to
`loadCompendiumFile` (`web\src\daggerheart\catalog-loader.ts`), which calls `loadCatalogSources`.
Everything that reads catalog entries (the sheet refresh in `persist.ts`, creation and level-up in
`rules.ts`, the compendium window, Demiplane import) sees its result.

- **Routing.** Each explicit source runs in exactly one interpreter. A source with `rules` runs in
  the v2 runtime (`dispatch.ts` `sheetSources`, the D1 surfaces and F1's commit path); every other
  source stays verbatim on the v1 engine (`engine.ts`), which reads no v2 key. The only key both
  shapes share is the presentation-only `texts`.
- **No on-load conversion live (R1 decision).** `LIVE_ON_LOAD_CONVERSION` is `false`: v1 sources
  of maintained and external catalogs keep running as v1. The host has no v1 converter, so it runs
  every v1 source as v1 (host reads, stored copies, host-owned actions); converting only in the
  browser would run one source as v2 in the browser and as v1 on the host. Maintained sources went
  live as v2 when R3 rewrote their JSON once. Since the user decision of 2026-12-04 the catalog files are the source of truth
  and are never regenerated (the rewrite script is retired; the v1 originals are a frozen test fixture, see
  [DAGGERHEART_DATA.md](DAGGERHEART_DATA.md#maintaining-the-maintained-catalogs)). `loadCompendiumFile(input, category, {convert: true})`
  applies the contract's on-load conversion for tests and for the later switch: an entry becomes v2
  only when every one of its sources converts (the coverage test's definition); otherwise all its v1
  sources stay v1 (status `v1`, and `legacy` for the unconvertible ones).
- **Envelopes.** A `version: 2` envelope is validated in full and may contain only v2 sources. Any
  other envelope is treated as version 1, which the host has already checked with its historical v1
  rules (`CatalogFiles.validate`). As on the host (`CatalogSources.validateV2Sources`), only its
  explicit v2 sources (all sources with `convert`) are passed to `loadCatalogSources`, each at its own
  position and without catalog templates, so v1 entries, malformed v1 parts and metadata load exactly
  as before. A v2 source in a version-1 envelope therefore cannot call a catalog template, and a
  sheet row that copies a v2 source never sees one either.
- **Failures are per source.** The host logs an invalid catalog and still serves it, so the loader
  never fails a category for its automation. A source that fails validation is left out of the
  batch and the rest is loaded again; it gets status `invalid` and runs in neither runtime. An invalid
  v2 block stays in the file: the sheet's v2 dispatch reports it on that source ("Invalid v2
  automation: ...", also on its stat breakdown rows) and refuses to run it, and the v1 engine reads no
  v2 key. A v1 source in a `version: 2` envelope loses its automation. Problems of a `version: 2`
  envelope itself are reported without failing its valid sources; a failure no single source can be
  blamed for (an unknown category, invalid templates) makes every remaining source invalid. Each
  problem carries diagnostics attributed to the served file (category, entry ID and name, JSON
  Pointer); `fetchCompendiumCategory` logs them with `console.warn` once per download and keeps them
  in `compendiumProblems(category)`. Every other entry, the sheet refresh, creation and level-up and
  import keep working.
- **Saved rows.** The sheet refresh copies catalog automation onto feature, heritage and domain-card
  rows as before, so a source that becomes v2 in the catalog becomes v2 on the sheet and B's legacy
  mapping seeds its state. The equipment metadata refresh (rest, mitigation, reaction options, timed
  actions, `disadvantageDie`) is v1 data merged into a v1 row; it is skipped when either the row or
  the catalog entry is v2, so a v2 block never gains v1 keys and a v1 row of a now-v2 entry keeps its
  own mechanics (task Q migrates such stored copies).
- **Fractional v1 modifiers.** v2 modifier values are whole numbers, while v1 adds a fractional
  constant `value` (without `divisor`) or `markedHpMultiplier`/`markedStressMultiplier` unrounded.
  The converter rejects these (`v1-unsupported`), so such a source stays on v1 with its v1 result
  instead of converting into a source that fails. No maintained entry uses one.
- **Accepted cosmetic difference.** Before the send, the roll dialog's preview shows a v1 roll
  modifier's dice as authored (`d4`), while the same converted v2 modifier shows `1d4`. The roll
  itself is the same.

### Stored copies (Q1)

Task Q1 converts v1 automation that a character sheet stores and no catalog refreshes. It runs in the browser on load,
in `convertStoredCopies` (`web\src\daggerheart\stored-copies.ts`), which `refreshCharacterAutomation` (`persist.ts`) calls
after the compendium refresh. That refresh runs only when a sheet loads (`loadCharacter`, the pop-out sheet), never on a
save, a render or a roll.

**Browser/host decision: the converted copy is persisted, and only where the host reads the stored copy.** The host has
no v1 converter. A conversion the host never sees would run one source as v2 in the browser and as v1 on the host, which
is why R1 kept on-load conversion off until the v1 host paths were retired. Q1 therefore converts only rows the host reads through the stored copy in every
scope. For such a row, its totals read the row (`SourceAutomation.of`), and its action-scope lookup
(`HostCatalog.Snapshot.automation`, `SourceAutomation.resolve`) falls back to the row, because no catalog indexes the name.
The converted row is saved with the sheet by the load's own first save: a loaded sheet that differs from the stored one
starts dirty (`rememberLoadedCharacter`), and the sheet window saves it after load. Every host path that reads a source
flushes pending sheet edits first (`useSheetAction`, and the v2 commit path's `prepare`), so the host already holds the v2
copy when it validates a batch or runs an action. The host then reads that copy through P4 like any v2 source (R2). No
host change, extra round trip or save-path work is needed, and no roll waits for anything. `Q1StoredCopiesTest` hydrates
the browser's converted sheet (shared fixture `q1-stored-copies.json`) against the real catalogs. It checks that the host
keeps every converted row and finds no catalog copy for any of them, and that its totals match the stored v1 sheet and the
browser.

**Which rows convert.** A row converts when all of the following hold:

- It is in `features`, `heritage`, `loadout`, `vault`, `activeWeapons`, `carriedWeapons`, `activeArmor`, `carriedArmor` or `inventory`.
- It holds a v1 source.
- No catalog object anywhere in the served files carries its name or the name of one of its spells. This is a superset of
  the host's name index, which covers every object with an `automation` in every file.
- It has no `catalog` link. A linked row follows its entry through `CatalogSheets`.
- It is not `custom`, `generated`, attached gear (`attachments`/`attachmentBase`), a paired row (`pairedItem`/`pairedWeapon`),
  a `witchTalisman` item or a Copycat card with a `borrowedCard`.

Nothing converts when no category is served (no compendium folder). The category whose converter rules the row follows
is its list's: features as `classes` features, heritage as `ancestries` features, cards as `domain-cards` entries (with
their spells), equipment as `weapons`, `armor`, `items` or `consumables` entries.

**Whole rows, never half-converted.** A row converts exactly as `loadCompendiumFile(..., {convert: true})` converts an entry.
Its own automation and every spell's convert, or none do. A row that cannot convert stays v1 byte for byte, with a
`console.warn` naming it, the diagnostics and the owning tasks. `storedCopyReports(sheet)` lists the outcome (`converted`,
`legacy`, or `held`) of every eligible row. A row that converts but would have been held back by the (retired) catalog rewrite's
`HOLD_BACK_RULES` (`hold-back.ts`, shared with the data migration) also stays v1, because a live path still reads
only its v1 form. Results are cached by row content, so an unchanged copy converts and warns once per page. A converted
row is v2 when it is saved, so later loads skip it.

**State.** The row keeps its `instanceId`. The `syncAutomationState` that follows in the load path seeds the new v2
source's counters, state and local resources from the legacy fields (`usage`, `resources`, `banishDifficulty`), as
described in [Persisted automation state](#persisted-automation-state). Character pools stay in `resources`. Effects the
row applied earlier stay v1 instances and keep running.

**Not converted, with blockers.**

| Stored copy | Why | Owner |
|---|---|---|
| Rows of a source a catalog names: linked rows, unlinked rows matching a name, and equipment overrides kept by `CatalogSheets`/`preferCatalogCopies` | The host reads the catalog copy for actions. A browser-converted override would be v2 for totals and the catalog's v1 for actions, or hydration would replace it with the catalog's v1 copy. Such rows already follow the catalog, which R3 rewrote. | Q2 (equipment overrides of a v2 entry) |
| Copycat's borrowed card | Host-owned: `CopycatCards.preserveSave` keeps the host's copy, and hydration rebuilds it from the catalog. It is v2 exactly when its catalog entry is. | none |
| Customize-copy catalog entries (`variantOf`) | They are catalog entries the host reads from the file. Converting them needs a rewrite of the DM's catalog file, which only the host may do (the Customize-copy API is append-only). New copies already copy a v2 base as v2. | Q2 (converted; see [Stored copies (Q2)](#stored-copies-q2)) |
| Stored effect instances (campaign effects, including DM custom effects) | DM effects are host-protected (`DmEffectProtection` refuses a save that changes them), and the host still runs v1 DM options. The host can convert them itself (`DmCustomEffects.toV2`, `convertV1DmEffect`). Other instances carry effect-instance data (`sourceKey`, `sourceActorId`, `manualChanges`) whose rows do not convert yet. | Q2 (DM effects, converted), Q3 (instance data) |
| Demiplane import output | Built from catalog entries (`recreateDemiplane`), so its rows hold the catalog copies; unmatched custom items carry no automation. | none |

Known gap: the host also indexes `*.json` files in the compendium folder whose names the compendium API does not serve
(not matching `[a-z0-9-]{1,64}`). The browser cannot see names in such a file. A row named only there would be converted,
and the host's next hydration would replace it with that file's copy. The save response hands that copy back to the browser
(the flush adopts the host's sheet), so both sides run the host's copy again after the first save.

### Stored copies (Q2)

Task Q2 converts the stored copies Q1 left to the host: saved DM effects and the DM's customized copies. Equipment overrides
of v2 entries stay v1 (decision below). Like Q1, each source converts whole or stays v1 byte for byte, no state is lost, and no
roll, save or host request waits for anything new: there is no extra round trip.

**Host and browser agreement.** Each converted copy has one writer, and both runtimes read what it wrote. The browser never
converts these copies itself:

- A DM effect lives on the sheet. The browser loads the host's hydrated sheet, so it receives the host's converted instance.
- A customized copy lives in the DM's catalog file, which both the host (P4) and every browser (the compendium) read. The file
  is rewritten once, and every client then reloads it.

A copy is therefore v1 on both sides or v2 on both sides, never one of each.

**Saved DM effects.** `DmCustomEffects.migrateStored` runs at the start of `OnlineSessionServer.refreshCatalogSheet`, so it
runs on every hydration and on every saved sheet. A compact save patches the raw stored file, so the saved sheet must be
converted too. The migration replaces each `dmManaged` v1 instance that `DmCustomEffects.storedV1Blocker` accepts with
`DmCustomEffects.toV2` of it. The result is the same JSON `convertV1DmEffect` builds (shared fixture `q2-stored-dm-effects.json`,
asserted by `DmCustomEffectsQ2Test` and `q2-stored-copies.test.ts`).

- **What stays v1.** `storedV1Blocker` accepts exactly the shape `createV1` writes. An instance stays v1 if it has:
  - a field `toV2` does not read, anywhere in it;
  - an invalid preset;
  - zero remaining uses;
  - use-limited options in different groups;
  - roll expiry without uses;
  - anything `v2Blocker` names (a duplicate damage-tag pair; mitigation presets convert since L3 and penalty dice since M3b).

  The browser converter rejects every case in the fixture. The host check may be stricter, never looser, so an instance it
  keeps v1 runs as v1 on both sides through the unchanged v1 host paths: host-rolled options, `consume`, `matchingRolls`.
- **State.** The instance keeps its `id`, so its state namespace `effect:<id>`, the DM's controls and the protection identity
  stay the same. `dmUsesRemaining` becomes the `dmUses` state's `initial`, and `dmUsesMax` becomes its `max`. With no saved
  state yet, `usesRemaining` reads the declared initial value.
- **Idempotent and cached.** The conversion is deterministic, and a converted instance is v2, so it is never converted again.
  Results are cached by the v1 JSON (256 entries), so a sheet that is still stored as v1 is converted once per distinct
  effect, not on every hydration.
- **Convergence.** The stored file becomes v2 on the sheet's next save by anyone. Until then hydration is read-only and the v1
  copy stays in the file. A browser save of a stale v1 copy is converted before `DmEffectProtection` compares it with the
  hydrated previous sheet, so the save is accepted as "unchanged".
- **Lossless.** `toV2` maps every field of the accepted shape (K6 table).

**Customized copies.** The DM compendium (`dm-compendium.ts`, the host's WebView) calls `convertCustomizedCopies`
(`customized-copies.ts`) when it opens and whenever the compendium revision changes. For each copyable category it does the
following:

1. It reads the file (`GET /api/dm/catalog/<category>`).
2. It converts the whole file with `loadCompendiumFile(..., {convert: true})`, so the converter's catalog-wide v1 pool
   identity check sees every v1 entry.
3. It selects each `variantOf` entry whose automation is v1, all of whose sources converted, that has no nested sources and
   no `HOLD_BACK_RULES` reason, and that declares no v1 pool also declared by a v2 entry of the file.
4. It sends one `POST /api/dm/catalog/<category>/convert` request with `{revision, conversions: [{id, from, automation}]}`.

`CatalogFiles.convertCopies` then checks and writes the file:

- It accepts only hosting-DM capability requests.
- Each named entry must be a `variantOf` copy with a whole-entry source, and `automation` must be a v2 block. Otherwise the
  request is refused (400).
- The copy must still hold `from` (a v1 block). JSON values are compared numerically (`CatalogFiles.sameJson`), so a
  hand-written `2.0` or `1e1` equals the browser's `2` or `10`. A copy that changed is refused alone: it stays v1, appears in
  the response's `refused` list, and the compendium retries it on the next catalog change. When every named copy is refused,
  nothing is written (409).
- The whole file must validate, so a new v2 block passes the v2 validator.
- On a stale revision it returns 409 and writes nothing.
- It replaces only those entries' text and leaves the rest of the file byte for byte, then broadcasts `catalogChanged`.

The write is atomic and durable, and the DM's entry saves (`overwriteEntry`, `createEntry`, task CE3) follow the same procedure:

1. The new bytes are staged in a temporary file beside the catalog and flushed (`FileChannel.force(true)`).
2. The catalog is re-read and its revision rechecked.
3. The backups are written, each flushed and moved into place atomically, from exactly the bytes just re-read.
4. The revision is checked once more, immediately before the atomic move.

A hand edit made before that last check is never overwritten (409), and the backups never miss it.

**Backups (bounded).** Each catalog file has at most two backups. Neither is a `*.json` file, so no index reads them:

- **`<category>.json.v1-original.bak`** holds the exact bytes from before the first conversion of that file. It is written
  once and never replaced. Renaming it back to `<category>.json` restores every copy as it was then.
- **`<category>.json.v1-copies.bak`** is one cumulative JSON record of the v1 automation of every copy ever converted in that
  file (`id`, `name`, `variantOf`, `revision`, `automation`). It only grows, so it also keeps copies that were added and
  converted after the first conversion. An unreadable record is never replaced: the conversion is refused instead.

We chose the original file plus a cumulative record over "first plus latest" backups, because a latest full-file backup
would be overwritten by the next conversion and drop the v1 form of the copies converted in between. Together, the two
files are a superset of every v1 copy the conversion ever replaced.

The request is idempotent: a converted copy is v2, so it is never listed again, and a repeated request is refused with 409.
A copy that cannot convert stays v1 and the compendium console names it once. Sheet rows linked to a converted copy follow
it through `CatalogSheets`: an unchanged row takes the v2 copy, and its usage and quantity stay.

**Equipment overrides of v2 entries stay v1 (decision).** This covers two kinds of row:

- a linked equipment row whose automation differs from its recorded catalog values (`CatalogSheets` keeps it whole on a
  version switch, G3g);
- a never-linked equipment row whose copy differs from the entry's (R3).

They are not converted, for three reasons:

- The host has no converter, so a conversion would have to be done in the browser and saved.
- The host reads the catalog copy for such a row's actions (`SourceAutomation.resolve`, catalog wins) and the override only
  for its totals. A browser-converted override would therefore run as v2 in the browser, while the host would check its
  batches against the catalog's differently tuned rules.
- A never-linked row that only holds the pre-R3 catalog copy cannot be told apart from a real override at run time: the v1
  originals (`catalog-v1-sources.json`) are a test resource.

Such rows keep running as before (totals read the override, actions read the catalog copy), and `CatalogFilesQ2Test` pins
that they stay whole. M owns their final conversion.

**Not converted in Q2:**

| Stored copy | Why | Owner |
|---|---|---|
| Effect instance rows (`manualChanges`, `sourceActorId`, `sourceKey`) and other campaign effects | Effect-instance data | Q3 |
| Equipment overrides of v2 entries | See the decision above | M |

**Versions.** `OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION` are unchanged.

- The new endpoint is additive and used only by the host's own WebView, which the same build serves.
- The v2 DM effect instance has been a saved and wire shape since K6. Every client is served by its host, so no peer reads a
  shape it does not know.
- DM Link messages carry no sheet automation.

### One-time data migration (Q3)

User decision 2026-12-02: saved v1 data is converted once, by a backed-up command, instead of by more on-load paths
(`web/src/automation-v2/data-migration.ts`, `npm run automation:migrate-data`; user steps in
[DAGGERHEART_DATA.md](DAGGERHEART_DATA.md#migrating-your-data-to-v2)). It is a TypeScript (vite-node) command because every
converter it runs is the browser's (`convert-v1.ts`, `stored-copies.ts`, `customized-copies.ts`), so a rerun after a later
conversion merge picks it up, and because its verification uses the browser engine. It reads the data folder directly, with
the app closed; it never goes through the host.

| Stored data | Conversion | Stays v1 (reported) |
|---|---|---|
| Rows no catalog names | Q1's `convertStoredCopies`, unchanged | Q1's legacy and held rows |
| Rows linked to or named by a catalog object whose copy is v2 | An unchanged linked copy (`row == catalog.values`) takes the catalog copy, as `CatalogSheets` does; any other row takes it only when converting its own v1 copy gives exactly the catalog's v2 copy (a stale copy, lossless by construction) | Overrides (equipment overrides of v2 entries: owner M), links to missing entries |
| DM effects | K6's `convertV1DmEffect` (Q2's shape) | What it rejects |
| Vitality effect | I5's `convertV1VitalityEffect` | What it rejects |
| Other effect instances | `convertV1EffectInstance` (below) | An effect applied by a source that is still v1 on the applying sheet (found by its v1 key when exactly one source has it, else by name; any v1 source of that name counts), or whose name a v1 source of the holder contains (v1 reads it by its v1 fields: counters, stances, pools); an unmapped `sourceKey` |
| Customize copies | Q2's `customizedCopyConversions`; only the copy's `automation` text is replaced (`replaceAutomationTexts`) | Q2's legacy and held copies |
| Other v1 catalog entries of the DM's folder (homebrew, external, outdated maintained entries; task M5) | As a whole entry within its whole file, exactly as the loader's conversion mode (every source of the entry, its features and spells, converts); only the converted sources' `automation` texts are replaced | An entry with a source the converter rejects (with its diagnostics), a HOLD_BACK_RULES reason, or a v1 pool a v2 entry of the file declares |
| Any other v1 `automation` left on a sheet (custom, generated, paired, attached or borrowed gear) | none | Reported by JSON Pointer (owner M) |

**Effect instances (`convertV1EffectInstance`).** A stored v1 instance (no `key`) becomes the v2 instance a host batch stores:
the definition fields convert as any effect's (`convertV1Effect`), and the instance data maps as follows. `id`, `until` and
`source` (already the applying source's name in v1) stay. `sourceActorId` stays. `sourceKey` holds the applying source's v1
key (`feat:<name>`, `card:<name>`, `card:<name>/<spell>`, `effect:<id>`...); v2 holds its instance key, so the migration maps it
through `sourceInstances` (`legacyKey` to `key`) on the applying sheet (the holder's, or `sourceActorId`'s in the same
campaign), and an `effect:<id>` key of the holder stays. A key that does not resolve to exactly one row with an instance ID
keeps the instance v1 (`v1-reference`). `manualChanges` is accepted only on the Manual override (`source:
"manual:armor-slots"`, stats `hp`, `stress`, `proficiency`, `evasion`, `trait.<Name>`, whole numbers) and kept verbatim: the
deltas sheet edit mode already applied, never folded. Its Armor adjustment becomes a passive `modify armorScore` rule
`modifiers-0`, which sheet edit mode edits in place (`engine.ts` `setManualArmor`; a v1 override keeps its `modifiers`). A map
token condition keeps its host-written `onlineCondition.tokenId` and `appliedByFullStress`. An authored effect that carries
`manualChanges`, `sourceActorId` or `sourceKey` is rejected (`v1-unsupported`).

**Safety.** Nothing is written when a campaign has an unfinished sheet transaction (`sheet-transfer.json`), when a file cannot
be read, when no characters are found (or a campaign folder holds sheets but no `campaign.json`), when a character cannot be loaded for verification, when a catalog file to change has a duplicate entry id, or when the catalog conversion alone changes a character's verification. Every file to change is copied into a
timestamped backup folder with a `manifest.json` (target path, SHA-256 before and after) before anything is written; each write
is a temporary file renamed into place, then read back. A failed write removes its temporary file and names the backup folder and the `--restore` command; each file is rechecked as unchanged just before its rename. `--restore` first checks every backup file against the manifest's `before` hash and refuses on a mismatch, then copies each back through a temporary file, skipping files changed since the
migration unless `--force`. A second run changes nothing (every converted source is v2; the plan is empty and no backup is
taken).

**Verification.** For each character, the stored sheet with the original catalogs and the converted sheet with the converted
catalogs are loaded as the browser loads a sheet (compact references resolved as `SheetReferences.resolve`, the compendium
refresh, `syncAutomationState`, `syncDerived`) and compared: traits, Evasion, Armor Score, thresholds, HP/Stress/Hope/Armor
slots and HP/Stress totals, Proficiency, loadout size, each source's counters, resources and state, each effect's lifetime,
DM uses and counter value, and the character pools; new v2 problems count as differences. A character that differs is not
written. Not compared: roll-time effects (what a rule adds to a roll, the effects a source applies when used) and counter maximums; the conversions' own tests cover those. `Q3DataMigrationTest` checks the fixture's characters on the host: hydrated as `refreshCatalogSheet` does, their
`CharacterSheetRules` totals are the same before and after and equal the browser's.

**Versions.** No wire or saved shape is new: the converted rows and instances are the shapes the host already stores.
`OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION` are unchanged.

### Rules, source scope and templates

An automation block is `{rules: Rule[], notes?: string[], texts?: Texts, presentation?}`. A rule is
`{id, trigger, condition?, label?, description?, texts?, presentation?, steps}`. `notes` are non-executable
table guidance. `texts` retains the existing presentation-only fields, allowed placeholders and
cost-appending semantics from `DAGGERHEART_DATA.md`; unknown fields/placeholders now fail validation.
User-invoked rules require a label, and every rule must set the texts the app shows of it (see "Required texts (TX2b)").
Conditions are booleans or `{expr: "..."}`, never truthy strings.
An intentionally empty action is valid and retains its normal labeled "used" report; it is not an
invalid-configuration fallback. Presentation hints include hidden/card-only controls, item-retention
and confirmation text for user-invoked rules, and hiding prose controls; they describe UI parity, and
[Sheet UI surfaces](#sheet-ui-surfaces) lists the ones the sheet honors so far.

| Trigger | Meaning |
|---|---|
| `{type: "passive"}` | Collect declarations and reversible modifiers while the source is active; never spend, roll or perform an action on a render. |
| `{type: "action", timing?, visibility?}` | Explicit invocation. `timing` is `action` (default), `downtime` or `rest`; `visibility` is `sheet` (default), `chat` or `both`. Timing and presentation do not grant extra rest slots. |
| `{type: "roll", phase, on, activation, audience?, scope?, defaultOn?, section?, repeatable?, group?, groupScope?}` | `phase` is `before` or `after`; `activation` is `automatic`, `optional` or before-roll `required`. `audience` defaults to `self`, with `ally` and `any` supported. `defaultOn` is only for optional before-roll choices; `section` (`result`, `feature`, `other`) is only for after-roll controls. `repeatable: true`, `group` (a label) and `groupScope` (`source`, the default, or `actor`; requires `group`) configure the per-roll claims of an after-roll rule ([Per-roll claims](#per-roll-claims-and-audiences-g2b)) and are rejected before a roll (code `trigger`). |
| `{type: "event", event}` | Core-owned notifications: `source.acquired`, `source.removed`, `character.created`, `character.leveled`, `rest.started`, `rest.move`, `rest.completed`, `rest.ended` (task RD1), `scene.ended`, `session.started`, `damage.before`, `damage.after`, `damage.dealt`, `hp.marked`, `action.used`, `attack.made`, `effect.applied`, `effect.expired`, `effect.removed`, and `entities.summoned` (task J0, run by a
`summonEntities` step, see [Entities (J0)](#entities-j0)). They configure extensions, not replacement core state transitions. |
| `{type: "event", event, activation?, defaultOn?}` | Optional/default activation is valid only for the choice events `damage.before` and the rest events (`rest.started`, `rest.move`, `rest.completed`, `rest.ended`; task RD1: a rest choice is `optional` or `automatic`, never `required`). Other events remain automatic. |
| `{type: "watch", condition, edge}` | Observes a typed boolean state condition on `enter` or `exit`; it does not poll arbitrary expressions or replace core lifecycle events. Task G3h runs them: the host applies host-applied watch rules on every normalized sheet change, the browser runs the others after each saved local change ([Reusable G3 extensions](#reusable-g3-extensions-g3h)). |

Roll `on` accepts `any`, `duality`, `trait`, `action`, `reaction`, `attack`, `damage`, `spellcast`,
`trait:<Trait>` or `source:<exact source tag>`. `action` excludes reactions and damage;
`duality` includes action/reaction Duality rolls, not plain/damage rolls. `trait` requires a trait.
Roll `scope` is `any` (default), `sourceWeapon`, `primaryWeapon`, `secondaryWeapon` or `anyWeapon`;
weapon scopes exclude unrelated spell-damage rolls. `sourceWeapon` means the originating weapon,
not whichever weapon is equipped first. An after-roll rule has one claim per character/source/rule/roll, which the
host records and checks ([Per-roll claims](#per-roll-claims-and-audiences-g2b)); this does not bypass its configured
counters.

Resource and counter IDs are **source-local**, not new global sheet keys. Source/instance identity and
its persistence are defined under [Persisted automation state](#persisted-automation-state), not inferred
from a feature's display name.
An explicit resource handle can be passed to a template/registered handler for cross-source work;
there is no implicit fallback to another source's pool. Core tracks stay first-class. A pool that one source
declares and others use is shared and bound explicitly by pool ID (`resource.pool`, `bindPool`); see
[Shared and cross-source pools](#shared-and-cross-source-pools).
`resource`/`counter` declarations occur directly in unconditional passive rules. Resource initialization
is once per source instance, not on re-equip/render; initial values cannot depend on other local resources.
Omitting a maximum means uncapped, not a cap inferred from a description. A counter without an action
still remains a declaration. Source absence does not itself prescribe deletion of saved state.

Catalog-level templates are shared by entries and nested sources in that document:
`{id, parameters: {name: ValueType}, steps, returns?: {type: ValueType, value}}`.
Parameters are required and exact; defaults and untyped extension bags are deliberately not supported.
A `call` supplies `{template, args, as?}`. Templates may call other templates, but cycles, including
calls hidden in branches or effect definitions, fail validation even when currently unreachable.
Shared use across categories is demonstrated by placing the same template definition in those catalogs;
there is no implicit cross-file template lookup or homebrew-pack loader. For reusable definitions
across files, a standalone library uses
`{format: "dmmap-daggerheart", version: 2, kind: "templates", templates: Template[]}`.
`loadTemplateLibrary(input, options?)` validates it; `options.templates` supplies other loaded
libraries. All libraries and a catalog's local templates share one ID namespace during validation.
Duplicate IDs, unknown calls and cycles across library boundaries fail. No implicit filesystem
lookup or homebrew-pack loader is introduced.

`ValueType` is `number`, `boolean`, `string`, `actor`, `roll`, `entity`, `effect`, `resource`,
`{array: ValueType, maxItems: 1..1000}`, `{object: {field: ValueType}}`,
`{enum: string[]}`, `{optional: ValueType}`, `{definition: "effect"|"rule"}` or
`{catalog: Category}`. Object fields are exact. Arrays are homogeneous and bounded; empty array
arguments adopt their declared element type. Optional handler parameters may be omitted and are
accessed only with `present()` or `coalesce()`. Enum and catalog-reference literals are checked at
load time; catalog membership is checked when the caller supplies `options.catalogs`. A definition
parameter accepts a complete effect or rule, which is structurally and semantically validated at
load time. Definitions are permitted only in registered handler signatures, not template parameters
or outputs. Handle types are distinct from strings and arbitrary JSON objects.

A `handler` step supplies `{handler, args, as?}`. Its behavior ID must be registered in
`options.handlers` with `{parameters, output?}` using those same types. Catalog data cannot
register code, invent a handler, bypass parameter checks or select code by a feature name.
The default registry is empty. Fixture signatures exercise reuse, not implemented handlers.
Implementations added later must enforce their mechanical/range constraints and execution budget.

### Ordered step primitives

Every step has a `type`; only result-producing steps accept `as`. Names bound under `results.<as>`
are immutable within that workflow scope and visible only to later steps. Branch/iteration-local
results do not escape; there is no implicit merge of branches. `forEach.item` is visible as
`locals.<item>` only inside its body, without shadowing an outer binding. Templates receive only
their parameters and the standard actor/source/GM context, not a caller's results or event.
Effect automation is a separate source: it does not implicitly capture transient results, parameters
or locals. Optional `effect.bindings` explicitly evaluates values at application time and exposes
their captured types/values as the effect's `params`; the effect's own actor context is its recipient.

| Primitive | Contract |
|---|---|
| `resource {id, label, initial, max?}` | Declare a numeric local pool with minimum zero. |
| `resource {pool?}` / `bindPool {id, pool, access}` | Share the resource as the character pool `pool` (its value is the character's, stored in the sheet's `resources` map), or bind a shared pool under the local resource ID `id` with `access` `read` or `write`. See [Shared and cross-source pools](#shared-and-cross-source-pools). |
| `resource {reset?, loss?, group?, groupMax?, cardOnly?, while?, display?}` | Configure a reset period/value, long-rest loss, shared pool cap and presentation hint without inventing recharge behavior. Rests apply `reset` and `loss` by v1's `resetOn`/`longRestLoss` rules (see "Period resets" under [Persisted automation state](#persisted-automation-state)). `while` (a shared pool only) holds the pool at 0 while it is false ([effect lifecycle](#effect-lifecycle-g3a)). `display` (also on `bindPool`) is the number the sheet shows instead of the stored value, read-only (see [Z5: last entries](#z5-last-entries)). |
| `counterMax {source, counter, max}` | Task G3h: while this source is active, the counter `counter` of the source whose usage key is `source` (`feat:`, `card:`, `weapon:`, `armor:` or `item:` and the name) allows at least `max` (a literal 1-1000000) uses. A host-read marker, directly in an unconditional passive rule (code `context`). See [Reusable G3 extensions](#reusable-g3-extensions-g3h). |
| `counter {id, max, per}` / `use {counter, deferred?}` | Declare and consume a shared use limit. A `deferred: true` use (task G2c, v1 `deferSourceUse`) fails the run with `exhausted` when no use is left, which blocks the row like any use, but consumes nothing and emits no operation: a later rule of the source consumes it. `per` is `rest`, `shortRest`, `longRest`, `scene` or `session`. A long rest satisfies short-rest/rest limits; scene limits also reset on rests/new sessions; session limits only on new sessions. Reconnects reset nothing. Where each reset runs: [Persisted automation state](#persisted-automation-state), "Period resets". |
| `state {id, valueType, initial?, reset?, max?, optional?}` / `setState {state, value}` or `setState {state, clear: true}` | Declare a source-namespaced persisted value and assign values of its declared scalar, enum or bounded-array type. Saved in the source's `automationState` record (see [Persisted automation state](#persisted-automation-state)). An `optional: true` state (task N2 for numbers; task I3 adds `string` and `enum` states) may hold no value: `initial` is then optional, the state reads as an optional value of its type (`present`, `coalesce`), `setState` stores a plain value and `clear: true` (optional states only) removes the saved value. `initial` is required otherwise. A `boolean` or array state cannot be optional (JSON Schema). See [Effect groups and element choice (I3)](#effect-groups-and-element-choice-i3). |
| `modify {stat, value}` | Passive additive stat modifier, including `trait.<Trait>`, all `traits`, `thresholds`, Evasion, Armor Score and Proficiency. |
| `grant {stat, amount, lifetime, record?}` | Capacity/stat grant. `lifetime: "source"` is passive and reversed on removal; `"permanent"` is an explicit non-passive grant. A permanent HP/Stress slot grant with a `record` (an effect handle of a `permanent` effect the run applied) is a host batch operation (task I5, see [Special card actions and permanent effects (I5)](#special-card-actions-and-permanent-effects-i5)); without one it declares intent only and the host refuses it. |
| `borrowCard {prompt, maxLevel, as}` | Task J3 ([Card borrowing](#card-borrowing-j3)): the player picks a domain card of another active character's loadout of printed level 1 to `maxLevel` (1-12); binds `{name, level, from}` (the card, its level and its lender's name) to `as`. A top-level step of an action rule (code `context`). A host batch operation. |
| `replaceAncestry {ancestry, feature}` | Task I6: replace the acting character's ancestry keeping one of its features (core-owned, a host batch operation); see [I6: ancestry choice](#i6-ancestry-choice). |
| `moveCard {operation, prompt?, permanent?, as?}` | Task J4: move a domain card between the loadout and the vault, or swap the source's own card with a vault card; see [Card vaulting (J4)](#card-vaulting-j4). A host batch operation; binds the vaulted card as `{name, level, domain}`. |
| `startCountdown {name, start, values?}` | Task I5: start a GM countdown of the session at `start` (1-100), named by `name` formatted with `values` like a report (at most 100 characters; the host clips a longer formatted name and replaces control characters). A host batch operation. |
| `spend {resource, amount, preview?}` | Pay a nonnegative cost: mark HP/Stress/Armor; subtract Hope/custom points. Unpayable costs fail, never clamp to a partial payment. Optional `preview` is a nonnegative number or expression that roll-option row text shows instead of `amount` (availability checks, combined-cost blocking and payment always use `amount`); v1 converts a roll option's `costConditions` with it because the v1 row keeps previewing the unconditioned base cost. Only a top-level spend of a before-roll rule honors it, so validation rejects it anywhere else (diagnostic code `preview`); a negative preview value shows as 0. v1 rolls an option table once after the send and applies its outcome silently. v2 cuts a roll option's rule before its first top-level `table` step (task F1): the steps before it (roll changes, costs, uses) stage, fold into the roll and commit (after the send, task F1b) or join like any option; the steps from the table onward are dry-run for their roll changes only (nothing shown, chained or committed), then run again after a successful send from the then-current state, seeing the literal results the first part bound, and commit with no report after the option stage, or join the requesting workflow while it still waits for its roll (a requested roll's or damage action's run, which then commits them with its own operations). So a before-roll rule's first `table` step must be a top-level step: a table nested in a `branch` or `forEach` before it is rejected (validation code `context`; the v1 converter always emits the option table as the rule's last top-level step). The roll dialog replays the first faces each part drew on every re-stage and in the post-send run, so a retried send or a retried declined commit never produces a new outcome. The part after the table may ask for nothing beyond the option's inline controls. |
| `change {resource, operation, amount, target?, as?}` | `gain` adds Hope/custom points; `clear` reduces marks/Hope/custom points; `mark` marks HP/Stress/Armor or subtracts custom points; `set` assigns a bounded value. `"all"` is only for clear/mark. Respect track caps, HP healing floors and core state rules. `as` returns the actual nonnegative amount changed, not the requested amount. An explicit actor target requires an explicit core track, not an ambiguous local pool. |
| `consumeItem {amount}` | Consume whole units of the inventory source after a successful invocation; invalid on non-inventory/effect sources. |
| `roll {dice, label?, as}` | Roll the explicit pool, returning a `roll` handle. `dice` is `{count, sides, bonus?}`; no random expression functions or implicit Proficiency multiplication. |
| `outgoingDamage {proficiency?, damageDie?, multiplier?, magic?, maximizeDie?, combo?, matchingDice?, linkedDamage?}` | Directly in a before-roll rule, at most one per rule. Every setting but `linkedDamage` is a constant (`linkedDamage` is a number value evaluated when the option is staged, so it can read the option's quantity and the actor's traits). On a damage roll the roll owner adds `proficiency` Proficiency dice, doubles the damage total and every contribution when `multiplier` is 2 (a host without roll multipliers blocks the roll), labels and tags the damage `magic`, and with `maximizeDie` shows a Damage die control on the option row (the dice of the damage expression being built) and replaces the chosen die by its maximum before sending. On any other roll (an attack) it carries the summed `proficiency` and the largest `damageDie` as the `proficiency:N` and `damageDie:N` source tags that the chat card hands to the damage dialog; `damageDie` and `magic` do nothing on a damage roll or an attack respectively, as in v1. `combo: true` makes a weapon damage roll carry the Combo die (`damageRules.comboDie`), requires a host that rolls Combo Strike, and allows only one Combo option to be selected across v1 and v2 options; it does nothing on other rolls. `matchingDice: true` makes a weapon damage roll carry `damageRules.matchingDice` (the host doubles the matching dice; a host without Sacred Resonance blocks the roll) and does nothing on other rolls. `linkedDamage` is carried by an attack or any other duality roll as the `linkedDamage:N` source tag (the sum over the selected options; the tag is present whenever an option has the setting, even for 0), which its chat card hands to the damage dialog; it does nothing on a damage roll. `critical: true` (task F4; requires `proficiency`) makes the Proficiency apply only while the damage roll is a critical hit: the damage dialog counts it while its Critical damage box is checked (opened from a critical attack, or ticked by hand), and an attack does not carry it. `minimumProficiency: 0` (task H1) makes a damage roll scale by the unfloored Proficiency (base plus modifiers, never below 0; `unflooredProficiency`) instead of the sheet's floor of 1 while the option is selected, v1 Deathrun's Proficiency floor. `rerollBelow` (task I4b) is a number value evaluated when the option is staged, like `linkedDamage`: a weapon damage roll carries the largest value over the selected v1 and v2 options as `damageRules.rerollBelow`, and the host rerolls every damage die below it once while it rolls ([Dice selection](#dice-selection-dice-of-a-pool-and-damage-rerolls-i4b)). |
| `rollModifier {value?, dice?, diceResource?}` | Add a flat/dice contribution. Before-roll selection computes contributions against the pre-payment roll snapshot; combined costs/uses are checked before submission. `diceResource` (task I4b, a pool ID, only before a roll and with `dice`) marks the contribution's dice as dice of that pool ([Dice selection](#dice-selection-dice-of-a-pool-and-damage-rerolls-i4b)). `dice` is `{count, sides, bonus?, subtract?}`: `subtract: true` (task M3b, only in a before-roll rule, validation code `context` elsewhere; the constant `true`, and only on a `rollModifier`'s dice) subtracts the dice from the roll, a penalty die such as v1's `-1d6` ([Subtracted dice](#subtracted-dice-m3b)). |
| `require {when, unavailable}` | Fails the run with diagnostic code `unavailable` and the message `unavailable` (`{source}` is replaced by the source's display name) when the boolean `when` is false. The sheet's pre-click and pre-selection dry runs report that message as the rule's blocker, so a row is shown disabled with it (a roll option row is a disabled, unticked checkbox with the message beneath; an after-roll trigger is a disabled button titled with it). `require` steps at the very start of a rule are the row's availability checks: the sheet reads them first, in order, before an exhausted use or an unpayable cost, which is the order of v1's `actionBlocker`. A `require` after any other step is checked only when the run reaches it, after those. Not allowed in passive rules. |
| `requestChatRoll {label, count, sides?, keep?, base?, minimumCount?, unavailable?, damage?, bonus?, spent?, spentOne?}` | Post a plain roll to the chat through the roll owner (`Interactions.requestChatRoll`): `count` dice of `sides` (the highest `keep` kept) after an optional named `base` value, sourced like the rule. The host rolls it, so the run never learns the result and the step has no `as`. `count` below `minimumCount` fails the run with `unavailable` when the step is reached, before the roll owner is asked; the sheet's pre-click availability dry run reports that message unless an earlier `requestAmount` stops it. A declined or unsent roll fails the run before its later steps and spends are applied; the step reads the sheet before the rule's spends, as v1 sent the roll first. On the sheet the roll is posted when the run completes, right before its commit and never after a host round trip (task F1b): a run that is cancelled or fails before then posts nothing, a post that fails commits nothing, and a commit the host rejects afterwards leaves the posted roll unpaid with a notice (see "Commit prefix"). Not allowed in before-roll rules. `spent` makes the roll a resource roll: the roll owner posts `count` dice of `sides` (plus the flat `bonus` after them) with a single breakdown line `<count> <spent>`, tagged with the source's key; `spentOne` (task TX0b, a nonblank label that requires `spent`) is the singular the line uses for a count of exactly 1 ("1 handful of gold", "2 handfuls of gold"; without it the line always uses `spent`); `spent` requires `sides` and excludes `keep` and `base`; `damage` and `bonus` (a whole number, never negative) require `spent`. With `damage` (`magic` or `physical`) it is a damage roll instead (damage label and `damage,magicdamage[,spelldamage]` or `damage,physicaldamage` tags, `spelldamage` for a domain card source) and carries no source key. `damage` without `spent` (task G2c) is the feature damage roll v1's host rolled at once: `count` dice of `sides` plus the flat `bonus` (requires `sides`, excludes `keep` and `base`), labelled with `label` and tagged `damage` (plus `magicdamage` for magic), as v1's host tagged it. `consequence` (task G2c, at most 1000 characters, `{result}` is its only placeholder) is the line v1's host showed on a feature roll's card under the source's name: the roll request carries it and the host shows it as the roll's `featureRoll` with `{result}` replaced by the total it rolled (an older host ignores it). `action` (task G2c) also tags the roll `featureAction:<source legacy key>:<action>`, as v1's host tagged the rolls it made for an action or trigger, so roll triggers that select that tag react to it. |
| `requestDamage {dice, damageType?, fixed?, extraDice?, spellcastCount?}` | Open the roll owner's damage dialog for a damage roll of the source (`Interactions.requestDamage`), as the sheet's own damage action does: `dice` is `{count, sides, bonus?}` with literal numbers, `damageType` is `physical` (the default) or `magic`, `fixed` keeps the dice from being scaled by Proficiency, `extraDice` adds that many dice to the pool and `spellcastCount` multiplies the dice count by the Spellcast trait total (no dice without a Spellcast trait). The dialog is titled and sourced like the rule's source row and enforces the cost and blocker of the rule while it is open: the roll is blocked when the rule can no longer run or its cost, added to the selected roll options' costs, cannot be paid. The owner rolls and posts the damage, so the run never learns the result and the step has no `as`; nothing is revealed before the send. Closing the dialog unsent cancels the run before any spend. When the player sends, the dialog sends the roll first; once it was sent and the dialog's v2 options joined through `NestedRuns`, the run finishes and commits in the background (task F1b). A send that fails keeps the dialog open for a retry and commits nothing; a commit the host rejects after the send leaves the roll in chat, unpaid, with a notice. The step is folded out of the host batch like `requestChatRoll`, and the sheet logs no action report for a run that contains it (the chat roll is the record). Not available in a before-roll rule. Task G2c adds: `critical` (boolean value) opens the dialog as a critical hit; `spell: true` makes it a spell's damage (magic unless `damageType` says otherwise, tagged `spelldamage`, titled by the rule's label), as v1's chat card opened a roll trigger's damage; and the weapon form `{weapon: "event", halfProficiency?: true}`, only in an after-roll rule and without `dice` or the dice settings, opens the damage dialog of the equipped weapon of the roll the rule reacts to (its Fear die initializes options that read the attack's Fear; `halfProficiency` halves the Proficiency dice, rounded up, as v1's Glancing Blow), which the owner sends as an ordinary damage roll to the attack's chat recipient (a whispered attack's damage stays whispered, as v1's host posted it). In an after-roll rule the dialog enforces the rule's cost and blocker against the posted roll, the roll is sent first and the run (with its per-roll claims) commits after the send; chat rolls of an after-roll rule are posted when the run completes, right before its commit. A sheet action whose `requestDamage` is the weapon of an attack (`requestRoll.weapon`) is run by that attack's chat Damage button with the attack's critical and Fear die. |
| `experienceCost {resource: "stress", multiplier}` | Replace the cost and multiplier of a selected Experience, directly in a before-roll rule. Multiple replacements or a missing Experience block the roll. |
| `experienceRefund {dice, diceText, min}` | Declare a passive Experience refund; its literal dice text must describe the same pool. The first active feature/heritage declaration rolls only when an Experience is used and reports its payment or refund. |
| `rollTrait {trait}` | Before-roll rules only. The roll uses the named trait (`trait` is a trait name or a string expression that evaluates to one; any other value fails the run) instead of the trait it names: the roll dialog replaces the trait contribution and recomputes the roll bonus with the new `trait:<name>` tag, so passive and effect modifiers keyed to the trait follow it. The posted roll keeps its original tags. When several selected options set a trait, the first in source order wins, as in v1 (a v1 and a v2 option compare by source order; a tie goes to the v1 option). Staged runs fold it without committing it. |
| `rollOutcome {outcome}` | Change a noncritical Duality outcome to Hope/Fear, not dice, total or automatic Hope rewards. Critical resolution stays core-owned. |
| `changeFear {operation, amount}` | Gain, clear or set Fear through the core-owned Fear track. |
| `chatRoll`, `table`, `requestRoll`, `requestAmount`, `rollDifficulty` | Represent plain chat rolls, bounded inclusive outcome tables, requested Duality/action rolls, bounded numeric input and a before-roll difficulty adjustment. `requestRoll.weapon` (task G2c) names an action rule of the same source with a top-level `requestDamage` of literal dice (validation codes `reference`, and `context` in a template; task G2e's `weaponEffect` names an action rule of an effect the rule applies instead, see below): the requested roll carries that damage as its feature weapon, named after the source (v1's `featureWeapon`), so the roll's bonuses see the weapon and its chat card offers the Damage button. The roll is also tagged `v2weapon:<source instance key>:<rule>`, and the button runs exactly that rule; a roll without the tag is resolved by the weapon's name, after every v1 source of that name. |
| `dualityDice {operation, ...}` | Configure advantage/disadvantage, die replacement/addition, flat bonuses, swaps and rerolls without feature-specific flags. Context rules distinguish before-roll edits from after-roll edits. After a roll, `swap`, `bonus {die, value}` and `reroll {die: hope|fear|duality}` change the posted roll (host-applied) and `repeat {die: duality|hope, withAdvantage?, withDisadvantage?}` posts it again as a new roll; the two `with` flags apply only to a `duality` repeat and exclude each other. See [Posted-roll changes](#posted-roll-changes-g2a). |
| `damageRoll`, `damageRules`, `adjustDamage` | Describe damage rolls, passive weapon damage rules and incoming-damage adjustment operations. Resolution and severity application remain code-owned. `adjustDamage {operation, amount?, resource?}` and the stage condition `damageGate {gate, severity?, amount?}` are allowed only in a `damage.before` rule (code `context`); see [Incoming damage and mitigation (L1)](#incoming-damage-and-mitigation-l1). So are the mitigation dice `damageDice {dice, success?, each?, as?}` (task L2a; `each` requires `success`, code `value`), see [Stored rolls and effect-coupled mitigation (L2a)](#stored-rolls-and-effect-coupled-mitigation-l2a). |
| `weaponProfile`, `weaponRestriction`, `reloading`, `attach` | Describe alternate weapon profiles, trait bounds, reload rules and attachment payloads as generic data. |
| `tokenLight {preset: "torch", rangeTiles?, color?, brightness?, flicker?, flickerSpeed?, castsShadows?, revealMode?}` / `tokenMovement {blocked}` | Host-read markers (task G3f), directly in an unconditional passive rule (validation code `context`); the settings carry the bounds of v1's `tokenLightSettings` in the JSON Schema. The host reads them from the stored copy through `SourceAutomation`: `ActorEquipmentLights` lights the actor's tokens from the first `activeWeapons` row with a `tokenLight` step (v1: `automation.tokenLight` and `tokenLightSettings`), and `MoveValidator` refuses the holder's player moves while a stored effect has a `tokenMovement {blocked: true}` step (v1: `EffectDef.blocksMovement`). An invalid v2 weapon light is reported like invalid v1 settings; an invalid v2 effect marker is logged and does not block. Other host-read effect flags (RD4's `phaseMovement`) extend `tokenMovement` rather than adding steps. |
| `generatedWeapon {name, slot, range, damage, damageType, hands, tier, trait, steps?}` | Task F4. A weapon the source grants: while the character has no other active weapon it is the only active weapon (the sheet row is marked `generated: "brawler"`, a saved value kept from before F4 that marks any source-granted weapon), and it is removed once another weapon is equipped. The first active source in sheet order that grants one (v1 `unarmedWeapon` or this step) wins. Only a top-level step of an unconditional passive rule, at most one per source (validation codes `context`, `duplicate`). `damage` is weapon damage text such as `d8+d6` (every die scales with Proficiency, as any weapon's). `trait` is a fixed trait, or `{state}` naming a declared `string` state, or an enum state of trait names, of the same source that holds the player's choice: the weapon row offers a trait select (`<name> trait`) that commits a silent `setState` of that state through the v2 commit path; while the state holds no saved trait the weapon keeps the trait it was generated with before, else takes the highest trait total (the first in trait order wins a tie), as v1 kept its first default. `steps` (1-16 `modify` steps only) are the weapon's own modifiers: they apply while it is the character's only active weapon (`RuntimeContext.generatedWeapon`, and on the host `PassiveStatFold`), never otherwise. |
| `rollReward {hope?, stress?}` | Task F4. A bonus on the roll's one reward claim (the Hope, and on a critical the Stress, the roller claims from a successful roll with Hope); each amount is a whole number from 1 to 100. Only in a roll reward rule (`isRollRewardRule`): an automatic after-roll rule for the roller's own roll (audience `self`, no `repeatable`, `group`, `groupScope` or `section`, no label, description, texts or presentation) whose steps are all `rollReward` (validation code `context`). Such a rule is never shown or run as a trigger: when the roll's reward button is painted, the roller's sheet adds the amounts of every reward rule whose trigger (`on`, `scope`) matches the posted roll and whose condition holds (`rollRewardBonus`), shows them on the button and names the rules in the claim (`/api/roll-reward` `bonuses: [{source, rule}]`). A rule whose condition cannot be evaluated adds nothing; the player is told once per source and session, not on every repaint. The host reads each named rule of the roller's sheet through the P4 accessor, requires it to be a roll reward rule and adds its literal amounts (Stress only on a critical); the client decides which rules apply, as for posted-roll changes. A named rule the host cannot resolve rejects the claim (400). Task I8: `instead: true` (no amounts) instead makes an alternative reward rule that closes the claim, see "Hope reward alternatives (I8)". |
| `restConfig`, `deathMove` | Configure supported rest slots/moves and death-move choices; lifecycle and resolution remain code-owned. `restConfig` is also the declaration of a rest choice or downtime action (task RD1, [Rest and downtime actions (RD1)](#rest-and-downtime-actions-rd1)). `deathMove {kind}` declares a death-move option and `deathMove {move}` is a death-move action (task RD4, [Death moves (RD4)](#death-moves-rd4)). |
| `repostRoll {where, count, prompt, label?, consequence?, unavailable?, as?}` | Task H1, after-roll rules only (their own steps, not a template). The player picks `count` (1-100) of the event roll's kept dice that `where` (with `die` in scope) selects, and the host posts the roll again as a new roll without them; at least one selected die must remain. See [Multi-target dice (H1)](#multi-target-dice-h1). |
| `editDice {roll, operation, where, value?, as?, anyPool?}` | Select from the finite referenced roll pool using a boolean `where` predicate with `die` in scope. `reroll`, `double`, `set` or `remove` edits only selected dice; only `set` takes `value`. Preserve unaffected dice and provenance. This is the declarative surface for dice-pool/reroll predicates, not a feature-specific handler. An edit of `event.roll` after a roll is applied by the host and binds no `as` ([Posted-roll changes](#posted-roll-changes-g2a)). `anyPool: true` (task I4b) lets a posted-roll edit select Combo Strike and subtracted dice too ([Dice selection](#dice-selection-dice-of-a-pool-and-damage-rerolls-i4b)). |
| `selectDice {prompt, roll, where?, min, max, maxLimit?, as}` | Task I4b. A dice picker over the dice of `roll` for which `where` holds (`die` in scope; every die without it). Binds the picked positions in `roll.dice` (`die.index`), ascending, as a number array of at most `max`. See [Dice selection](#dice-selection-dice-of-a-pool-and-damage-rerolls-i4b). |
| `choose {prompt, options, min, max, as}` | Select distinct IDs from explicit `{id, label, condition?}` options. Returns a bounded string array; labels never determine availability. |
| `choose.optionsFrom` / `selectEntities` | Derive bounded choices from catalog data or a declared entity collection; validate IDs, labels, filters and entity kind. |
| `selectTargets {prompt, from, includeSelf, min, max, filter?, as}` | Select a bounded actor array from `connectedParty` or `allActors` (including offline saved actors). Optional `filter` sees `candidate`; `includeSelf` is explicit. |
| `let {value, as}` | Bind a typed value at this step, including snapshots needed before later spending/changing a pool. |
| `branch {condition, then, else?}` | Execute exactly one ordered branch; omitted `else` is empty. Both branches are validated. |
| `forEach {collection, item, index?, maxIterations, steps, collect?, as?}` | Iterate a finite typed collection. Optional `index` (task Z3) also binds the item's zero-based position as `locals.<index>` (a number; a name other than the item's). Optional `collect` plus `as` returns a bounded array from body scope; both are required together. If the collection exceeds its cap, fail rather than truncate. There is no `while`, recursive call or unbounded repeat. |
| `call` / `handler` | Invoke the validated template/signature above. `as` is invalid when no output is declared. |
| `applyEffect {effect, target?, as?}` / `removeEffect {key, target?}` / `removeEffect {self: true}` | Apply/remove typed effects subject to core ownership/protection. `removeEffect {self: true}` (task Z3, without `key`, `target` or `fromSource`) ends the running effect instance itself, not every effect of its key; only an effect's own rules can run it (any other source fails with code `context`). An effect with `bindings` fills `{name}` placeholders of its text (I7), and since Z3 also of its name and of its own rules' labels and descriptions, as it is applied (each placeholder must name a scalar binding, code `text`). An effect is `{key, name, kind, duration, stacking, text?, bindings?, ends?, while?, onlineCondition?, automation?}`. Each end condition has a lifecycle `event`, optional boolean `when`, optional `count`, optional `actor: "holder"|"source"` and optional `unlessOption`; the [effect lifecycle](#effect-lifecycle-g3a) runs them and `while`. `kind` is `buff`/`debuff`; `duration` uses the existing manual/rest/scene/session meanings. `stacking` is `stack`, `replaceSource`, or actor-wide `replaceKey`. Keys and display names are separate. An optional `group` (an ID, task I3) first replaces the holder's other effects of that group, whatever their key or source ([Effect groups and element choice (I3)](#effect-groups-and-element-choice-i3)). An optional `linked {to: "party", effect}` (task K2) gives the party a copy of `effect` while the holder carries this one ([Linked grants and source ends (K2)](#linked-grants-and-source-ends-k2)). |
| `createEntity`, `selectEntities`, `updateEntity`, `removeEntity`, `setMode`, `clearMode` | Describe bounded source-owned entities and mutually exclusive named modes; entity stats are declared and validated per source. They persist in the source's `entities`/`modes` (see [Persisted automation state](#persisted-automation-state)); the sheet shows them on the source row and reports their changes (F2, [Entities (J0)](#entities-j0)). |
| `companion {evasion, stress, maxStress, damage, range, dice, ranges, options}` / `companionTraining {count}` / `companionIntercept {armored?}` | Task J2: the companion declaration and extra training picks the code-owned companion lifecycle reads (directly in an unconditional passive rule, one each per source), and the mitigation declaration of the companion taking the hit (`damage.before` only). See [Companion lifecycle (J2)](#companion-lifecycle-j2). |
| `entityPool {resource, name}` / `summonEntities {count, unavailable?}` | Task J0: counted entities in a resource pool, and the action step that adds them to the active sources' entity pools within their limits, running each pool's source's `entities.summoned` rules. See [Entities (J0)](#entities-j0). |
| `helpAlly {die, spellcastOnly?}` / `helpDie {die}` / `helpExperiences` / `helpEvasion {amount, counter}` | Task K1: a way to Help an Ally (directly in an action rule, run from the core Help an Ally dialog, which names the ally), and the helper's passive help die, Experiences and Evasion markers. See [Help an Ally (K1)](#help-an-ally-k1). |
| `report {text, values?}` | Format explicit scalar substitutions using the existing brace escaping. A value may also be a bounded array of scalars, which is listed as its items joined by ", " (task F2; for example the faces of a roll collected with `forEach`). Missing substitutions fail; report text never executes mechanics. |

`resource` references are `{track: "hp"|"stress"|"hope"|"armor"|"scars"|"permanentHp"|"gold"|"companionStress"}` (`companionStress`: task J2, the companion's Stress), `{resource: "<local ID>"}` (a declared resource or a pool binding),
or an expression returning a typed resource handle. Actor targets are expressions returning actor handles.
Primitive calculations use the staged local state in order, except the documented pre-payment roll
snapshot. Cancellation or rejection must not leak staged costs, uses, inventory or effects. The task C
runtime stages a single rule run (see [Runtime](#runtime)); G1 defines the host commit boundary.

### Host batch transactions (G1)

`buildBatch` and `commitBatch` in `web/src/automation-v2/batch.ts` turn one completed staged result
into one `POST /api/automation/batch` request. An empty operation list makes no request. The browser
maps workflow actor IDs to Online Play character IDs and adds the source counter's reset period to
each `use` operation; runtime semantics and staged results are unchanged.

The version-1 request is a closed JSON object:

```json
{
  "version": 1,
  "actorId": "<acting character ID>",
  "source": { "key": "<source instance key>", "name": "<display name>" },
  "rule": "<local rule ID>",
  "label": "<optional action label>",
  "sources": {
    "<source key>": {
      "expected": null,
      "kind": "feature",
      "name": "<source name>"
    }
  },
  "operations": [],
  "reports": [{ "title": "<report title>", "lines": ["<line>"], "rollSource": { "name": "", "text": "", "source": "" } }],
  "requestId": "<client-generated ID>"
}
```

`expected` is the exact persisted source record read before the workflow, or `null` when the record
was absent. Every source written by an operation must be included.

**One batch per sheet commit request (task F1).** `buildRequestBatch` turns a whole `V2CommitRequest` (several
chained runs, for example the selected roll options of one roll) into one batch, so the runs commit all or
nothing: the first run's source and rule identify the workflow, every touched source is expected as it was
before the first run, and operations keep run order. Runs that do not chain (a run's `before` is not the
previous run's staged state) are refused before anything is sent. `hostCommit` is the sheet's commit callback
on Online Play: it saves pending sheet edits, sends the batch, shows the committed sheet (or reloads it after
a conflict), and resolves false after telling the player when nothing was applied. Operations of any declared
source may appear in one batch; an applied effect is named after its own operation source's declared name, and a
blank declared name for it rejects the batch.

A request of several runs also sends `runs: [{source, rule, operations, label?}]` (at most 100; the first is the
workflow source and rule; the counts cover `operations` exactly, in order; `label` labels that run's posted-roll
changes). The host authorizes each run's posted-roll changes (G2a) by that run's own source and rule, so the automatic
triggers of one roll, which share its roll reference, change the roll in one batch: the roll is checked once and their
changes apply in order. A request whose runs change different rolls in chat is refused before sending. The requested
roll's own run commits its rest before that roll's automatic triggers run (`RollGate.settled`), so the triggers' batch
starts from the committed sheet. Shared-pool operations (N1, `{resource: {actor, pool}}`) need no source snapshot: the
host checks their `before` values, so the prefix and remainder batches of a requested roll carry the pool values staged
at each point, and manual adjustment of a pool resource sets the pool. Each run of a multi-run batch is the running
source of its own operations' pool and state writes (N2's `poolWrite` and `stateWrite`), so each source writes only its
own state and the pools it shares or write-binds.

**Idempotency (`requestId`).** Every batch `buildRequestBatch` builds carries a new client-generated `requestId`
(8-128 of `A-Z a-z 0-9 _ -`; validated after the version check, like `reports`, on the host's de-duplication path
too). The host remembers the IDs of
batches it applied, per campaign and acting character, bounded to the 1000 most recent: a request with a
remembered ID returns success with the current sheet and applies and posts nothing. Rejected batches are not
remembered (they applied nothing), so the same ID can still apply later. `hostCommit` treats an error answer from the
host's batch handler (an HTTP error status with the host's JSON `error` body, other than 502, 503 or 504) as known:
nothing was applied. A network error, an unreadable success response, a 502/503/504 and any error response whose body
is not the host's JSON error (a proxy's page) are unknown outcomes: the sheet is reloaded and the player is asked whether to send the very same batch again (same
`requestId`, so at most one of them applies); if they decline, the commit resolves false with a message that it is
not known whether it applied, never "nothing was applied". The ID is optional on the wire and additive to the
unreleased version-1 batch.

The optional `reports` list (at most 20, each a non-blank title of at most 240 characters, at most 100 lines
of at most 1000 characters, and an optional roll source `{name, text, source}`) replaces the host's default
message: the host posts one "ACTION USED" message per report, in order, for the acting character, and the
first carries the batch's `automationRolls`. An empty list posts no message (only a death-move result or the
host's lines about a roll in chat that the batch changed still get the default one, titled by `label`), which is
how roll-option payments, table options, resource adjustments and runs without a report (v1 posts nothing for
them) commit silently. A declared nested source (a spell, a borrowed card, an effect feature) must carry the name
of the sheet row it reaches; a spell the stored card does not hold yet (a legacy unlinked card) is accepted by the
name its key carries only directly under a domain card row (`<card>/spell:<name>`, not under a borrowed card) and only
when the catalog indexes that card's spell, exactly as the host reads such spells from the catalog. Writes to a declared source rely on that
check. Without `reports` the host posts its default
single message. The sheet sends its own report lines (the same text it would log), so with `hostCommit` it
does not log them a second time (`SheetViewOptions.v2CommitReports`). `operations` preserves runtime
order; supported entries are `spend`, `change`, `changeFear`, `startCountdown`, `borrowCard` (task J3) and recorded permanent `grant` (task I5), `use` (plus its `per` reset period),
`consumeItem`, `setState`, `applyEffect`, `removeEffect`, `createEntity`, `updateEntity`,
`removeEntity`, `setMode`, `clearMode`, `report`, and the roll/report operations `roll`, `chatRoll`,
`damageRoll`, `table`, `editDice` and `requestRoll`. Passive operations and unknown or handler-emitted
operation types are rejected with an error naming the unsupported type. Entity-held effects are
rejected because the runtime keeps those holders only for the current run. `updateEntity.stats` is the
entity's complete post-update stat map as staged by the runtime, for both `set` and `add`. The host
stores it after bounds-checking every value and requiring it to keep all saved stat names. For `add`,
it must have exactly the saved names.

The host authorizes the acting character through the existing ownership check and accepts only active
cross-actor targets with a saved sheet. It rejects oversized requests (512 KiB), more than 1000
operations, unsupported fields, invalid state values, out-of-bounds track/Fear/item/counter changes,
and stale source records or operation `before` values. Track and Fear results are recomputed against
host maxima; custom source-resource initial values and declared maxima are not present in the
operation contract, so the host checks finite bounded values and operation continuity instead. Shared pools are the
exception: the host evaluates their declarations itself (task N2, see [Shared and cross-source pools](#shared-and-cross-source-pools)).
Validation and replay happen on copies. A valid batch is journaled with its single action message and
any Fear update; a rejected batch persists and broadcasts nothing. Conflicts return HTTP 409 with the
latest acting sheet and version when available; other validation and permission failures return an
actionable error response.

**Roll trust boundary:** roll operations retain client-provided totals, outcomes, success, and
difficulty. The host validates the closed roll-data shape, finite values, dice count/sides and
non-Duality consistency, but does not reroll or derive the result. The host includes the accepted
operations in the action message's optional `automationRolls` field. Tests cover both acceptance of
an internally inconsistent but structurally valid result and rejection of malformed roll data.

The endpoint and optional chat field are additive to the existing HTTP/WebSocket contracts, so
`OnlineProtocol.VERSION` remains unchanged. F1's optional `reports` field is part of the same unreleased
version-1 batch (no released host has the endpoint), so it needs no version change either. `RemoteCompatibility.VERSION` is unchanged because DM
Link contracts are unaffected. A client against a host without this endpoint receives an actionable
"update the host" error. Since the staged runtime has no saved sheet revisions or HP healing floor,
the host checks the values available in the batch against current sheets and independently enforces
the locked-HP floor; unsaved client-side sheet edits can therefore produce a stale conflict.

### Posted-roll changes (G2a)

An after-roll rule may change the roll that triggered it, which is already in chat. The browser runs the rule and
chooses the change; the host applies it to its stored roll message, persists it with the batch and broadcasts the
updated roll. Only the host changes a roll in chat, so these changes are host-applied, but they stay inside the roll
trust boundary above: the client still decides which rule applies (its conditions read `event.roll` in the browser),
and the host rolls any new faces itself rather than accepting faces from the client.

Posted-roll operations are the after-roll operations that `isPostedRollChange` (`surfaces.ts`) selects:

| Operation | Host change (`PostedRollEdits.java`) |
|---|---|
| `rollModifier {value?, dice?}` | Adds the value, and rolls and adds the dice, as one new breakdown entry each (labelled with the batch label), like v1 `addDice`. |
| `rollOutcome {outcome}` | Sets a noncritical Duality outcome. |
| `dualityDice {operation: "swap"}` | Swaps different Hope and Fear dice; the total is unchanged and the outcome follows the dice. |
| `dualityDice {operation: "bonus", die, value}` | Adds a whole `value` from 1 to 100 to that die, the total and the expression, with a note; the outcome follows the dice. |
| `dualityDice {operation: "reroll", die}` | Rerolls the Hope die, the Fear die or both (`duality`); the total and outcome follow. |
| `dualityDice {operation: "extraDie", die}` | Task G2e: rolls an extra Hope or Fear die (the size of that Duality die, no `size`) and keeps the higher of it and the rolled die; the total and outcome follow (`PostedRollEdits.extraDualityDie`, which v1's `extraHopeDie` now shares). |
| `editDice` of `event.roll` | Rerolls, doubles (exactly one die, as v1) or sets (`values`) the selected dice; `remove` is not available for a posted roll. Combo Strike dice (`pool: "combo"`) and subtracted dice such as a disadvantage die (`pool: "subtracted"`) cannot be selected, as v1 offers neither, unless the operation carries `anyPool: true` (task I4b), which only a step with `anyPool` authorizes (and the reverse). |

`dualityDice {operation: "repeat", die: "duality" | "hope", withAdvantage?, withDisadvantage?}` is not a change of the
posted roll: once the run is committed, the roll owner posts the roll again as a new roll tagged `reroll`, or a new
Hope die alone, exactly as v1's chat card sends a trigger's `reroll` (`rerollRequestFor` in `rollbuttons.ts`). The
advantage die is the largest of the roll's selected v1 and v2 options (v2 options by their `option:` tag), the
disadvantage die that of the sheet's effects (v2: automatic, unconditional before-roll rules); both default to d6.
`commitRun` folds it out of `result.operations`; `buildBatch` rejects it. If it cannot be sent, the sheet shows v1's
"Not connected. The reroll was not sent." after the commit.

The runtime never learns the new faces of a posted-roll change. An `editDice` of the event roll emits
`{type: "editDice", source, from: "event-roll", operation, dice, values?}` with the indexes of the selected
`event.roll.dice` entries and fails when it binds `as` (code `unsupported`); it still cannot select the Hope or Fear
die, which only `dualityDice` changes, nor a `combo` or `subtracted` die, and `double` must select exactly one die. The
validator rejects `rollModifier`, `rollOutcome` and posted-roll `dualityDice` steps inside a template called from an
after-roll rule, and an `editDice` there whose roll comes from the template's `params` (which may be the event roll)
(code `context`), because the host authorizes only a rule's own steps; the runtime also fails an edit of the event roll
inside a template. As in v1, an edit of a damage roll a feature doubled grows the dice-less doubling entry by the change
and the total by twice it (`PostedRollEdits.doubleIntoDoublingEntry`). Stored rolls identify that entry only by its
label (Smite, Invoke Torment, First Strike), so the shared check keeps v1's labels; marking the entry where the host
creates it is an I4 follow-up. An after-roll `swap`, `bonus` or `reroll` fails the run on a roll without
Duality dice, and an after-roll `bonus` must evaluate to a whole number from 1 to 100.

**Kept and dropped dice.** `RollDetail` does not declare kept or dropped status. Both sides derive it from each
breakdown entry's expression (its keep-highest or keep-lowest term) and the current faces: the browser's
`event.roll.dice[].kept` when it reconstructs the roll, and the host when it recomputes an edited entry's total
(`DiceRoller.totalFor`, as v1's damage dice edits do). The one stored exception is Help Ally's pool of single advantage
dice: the host keeps only the highest (`HelpAllyRules.refreshPool`), stores the other entries' indexes in an extra
`dropped` field and zeroes their totals. The browser reads that `dropped` field as not kept, and the host runs
`refreshPool` again after every dice edit, as v1 does after its luck charm reroll. So:

- predicates and conditions see every face, kept and dropped (`event.roll.dice`, and `event.roll.faces`, every face of
  the message's `rolls` in order, including faces no expression term accounts for, which v1's `containsDie` reads);
- a dropped die can be selected and edited; the total changes only if it is kept after the edit;
- an edit can change which dice of an entry are kept (rerolling the kept die of `2d20kh1` low can make the other one
  kept), because keep status is recomputed from the new faces, never carried over;
- an entry's non-dice adjustments are kept: its total changes by the difference of its formula totals.

**Wire.** The G1 request gains an optional `roll: {id, ts, rolls, total}`: the posted roll (its chat message `id` and
`ts`) with the faces and total the run read. It is required exactly when the operations contain a posted-roll change.
`V2CommitRun.roll` carries it, plus `dice`, the position of each `event.roll.dice` entry among the message's faces,
which `buildBatch` uses to turn `editDice` indexes into face positions (the `roll` it sends has no `dice`). The host:

- finds the roll among this session's rolls and requires it to be visible to the acting character's player and made by an
  active character (the rule's audience is checked against the roller, see G2b below), and checks once, before applying
  anything, that its current `rolls` and
  `total` equal the request's (else 409: the roll changed in chat). The batch's operations then apply in order, so all
  posted-roll changes of one interaction (one rule run, a `forEach`, or the automatic triggers of one roll) must be one
  batch: a second batch against the same reference is stale;
- reads the workflow source's automation through `SourceAutomation` with the action-scope copy rule (the catalog copy
  when the catalog indexes the source, else the stored copy; effects and spells by their stored or catalog copy),
  validates it as v2, and requires the batch's `rule` to be an after-roll rule of a matching audience whose trigger `on` selects
  the posted roll (from its tags, as `rollMatches` does) and whose steps (top level, branches, `forEach` and table outcomes)
  contain a step of the operation's kind: the same `dualityDice` operation and die, the same `rollOutcome`, an `editDice`
  with the same operation, or a `rollModifier`. Literal numbers of that step (a `rollModifier` value, dice count, sides
  and bonus, a `bonus` value, a `set` value) must equal the operation's; expression-valued ones are bounded by the schema
  limits (dice count by the host's dice limit, sides 2-1000, values and bonuses within 1000, a Duality bonus 1-100). Every
  posted-roll operation must come from the workflow source. A batch of several rule runs (F1's `runs`, for example the
  automatic triggers of one roll) is checked per run instead: each run's posted-roll operations must come from that run's
  source and be authorized by its rule, read the same way and once per batch. Step allowances are counted per source and
  rule across the whole batch, so repeating a rule in several runs does not renew them. The host's report lines about the
  roll follow the report of the run that made them (the sheet sends one report per run, in order). Each step authorizes only as many operations per batch as one
  run can produce: one for a step outside any `forEach`, and inside a loop its `maxIterations` (multiplied through nested
  loops), where a loop over `event.roll.dice` or `event.roll.faces` runs at most once per die of the posted roll.
  Collections are expressions without array literals, so no other size is known statically. Two things stay outside this
  check: conditions and branches are evaluated by the client (a step in a branch the run did not take still authorizes its
  one operation), under the roll trust boundary. Repeating a rule on the same roll in separate batches is stopped by the
  host's per-roll claims, and the trigger's `scope` is checked against the roll's identity (both G2b, below);
- applies the operations in order to a copy, adds their report lines to the action message, and persists the edited
  roll in the same store transaction as the sheets (with the Fear update when there is one). A rejected batch changes
  neither the roll nor any sheet.

This is additive: an older host rejects the request field or the operation types with an error naming them, and no
existing message changes, so `OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION` are unchanged. Posted-roll
operations are not listed in the message's `automationRolls`. `damageRules`, `rollDifficulty` and `adjustDamage` after a
roll stay blocked by `postedRollChange`; the validator already rejects all three there. `RollData.faces` (optional, every
face of the message) is accepted in roll data sent to the host as well.

### Per-roll claims and audiences (G2b)

**Claims.** Every after-roll run names its roll: `commitRun` attaches the roll to every after-roll run, `needsCommit` treats such
a run as needing a commit even without operations, `buildBatch` sends the batch's `roll` for it, and `commitBatch` posts a batch
with a `roll` even when its operation list is empty. The host (`AutomationBatch.claimRoll`), after the stale check and before any
operation, records the rule's claims on the stored roll message in v1's `featureUses` list:

- `<actor>:v2:<source>:<rule>` unless the trigger is `repeatable` (v1 `repeatable`);
- `<actor>:v2:<source>:group:<group>` for a `group` (v1 `exclusiveRollGroup`), or `<actor>:v2:group:<group>` with
  `groupScope: "actor"`, a group shared by every source of the character (v1's once-per-effect `<actor>:effectBonus:<effect>`
  claim of a `dualityDieBonus` beside `endEffect` converts to an actor group named after the effect).

A claim that is already present rejects the batch with 409 ("This feature was already used on that roll." or "Another choice from
this feature was already used on that roll.", v1's messages) and changes nothing. The claims persist with the roll in the same
store transaction as the sheets and reach every client in the roll update (`rollUpdate.featureUses`, an existing field) and in
history after a reconnect; a duplicate delivery of a batch is stale or claimed. v2 claims never collide with v1's
`<actor>:<legacy key>:<id>` entries. The sheet hides a rule whose claims the roll's `featureUses` (or this client, before the
roll update arrives) holds, keeps a `repeatable` rule's button after it was applied, and runs at most one automatic rule of a
claim group per roll. The host claims every run of the batch (F1's `runs`) whose rule is an after-roll rule of that run's own
(host-resolved v2) source, with that source's rules, audience and scope, all into the roll's one `featureUses` list: two runs of one
batch that share a claim or claim group reject it, and a run that is not an after-roll rule (for example the workflow run of a
batch that requested a roll) claims nothing. A batch with such a run must name its roll (400 "An after-roll rule must name the roll
in chat it reacts to."), so its operations cannot be repeated unclaimed. Remaining trust gap, for a later host-authorization pass: the host does
not tie actor-only operations (`spend`, `change`, `report` and so on) to the steps of the named rule, so a batch naming any rule
that is not an after-roll rule (or a source the host does not resolve as v2) can carry them.

**Scope.** The host derives the roll's identity from the roller's stored sheet when the roll is posted (`RollIdentity.derive`,
mirroring `sheetRollEvent` and `postedRoll`) and stores it on the message as `rollIdentity: {weapon?: {name, range, damageType,
own, slot?, source?}, spellCard?: {id, domain}}`: the effect replacement weapon or the active weapon of that name (after a
`weaponProfile:` alternate of its stored v1 `alternateProfiles`), else the companion attack (not own), else a generated weapon of the sheet with its own range and damage type (not own), else the
name with no range and the damage type of its tags (a
feature or spell weapon the browser generates, not own); a Copycat borrowed card counts only while its source actor is enabled; `slot` and `source` (the weapon row's instance ID) only for an own weapon
on a roll without `spelldamage`, as `RollMeta.weapon`. A batch checks the trigger `scope` against it: `anyWeapon` needs a slot,
`primaryWeapon`/`secondaryWeapon` that slot, and `sourceWeapon` the workflow source's own weapon on the holder's own roll (403
otherwise). A roll posted before this host version has its identity derived when a batch names it.

**Audiences.** A batch's rule may react to another character's roll that is visible to the acting player: `self` requires the
acting character to be the roller, `ally` requires another roller, `any` accepts both (403 otherwise; v1's messages). Posted-roll
changes of an `ally` or `any` rule apply to the other character's roll. Every sheet a client controls offers its after-roll
rules on each roll card (`rollbuttons.ts` asks each sheet, as v1 loops over them); a sheet reads its own roll from its saved
request as before, and another character's roll from the message and its `rollIdentity` only (`postedRoll(..., viewer)`), with
the roller as a workflow actor other than `self` and no `source` weapon. Automatic rules still run only for the sheet's own
sent roll, as v1's host runs automatic triggers for the roller only. A `repeat` with advantage or disadvantage of another
character's roll needs that character's sheet and is blocked with v1's message ("The rolling character's sheet is unavailable.
Ask its player to make the reroll."); v1 also allows it when the same client controls the roller's sheet.

**Wire and compatibility.** Additive: `rollIdentity` is a new optional field of roll messages built by the host (older clients
ignore it), v2 claims are new strings in the existing `featureUses` list, and the G1 batch now accepts a `roll` without a
posted-roll change (an older host rejects that request with its error). No message or field changes meaning for v1 clients, so
`OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION` are unchanged.

### Roll option effects, matching dice and attack outcome (G2d)

**`RollOption.effect`.** v1 starts the option's effect with the first roll that selects it; while an effect of that name is active the
same row comes back ticked, "active - no cost", with its roll contributions only (no blocker, cost, use, item, `steps` or second
effect). The converter emits two rules with disjoint conditions: `option-<id>` (condition `!hasEffect("<name>")`; the option's costs,
uses, item and steps, then `applyEffect`; its row notes "then stays active for the scene" or "as an effect" when it costs something, as
v1 does) and `option-<id>-active` (condition `hasEffect("<name>")`, `defaultOn`, note "active - no cost", the contribution steps
only). Both carry the option's `presentation.optionId`, so the roll's `option:` tag is v1's. The effect commits with the roll's other
options in one G1 batch (task F1). An option with an effect is rejected beside `quantity`, `input`, `selectAmount`, `resourceRoll`,
`hopeDice`, `actionRoll`, `sendRoll`, `timing`, `damage`, `report`, `table`, `check`, `uses`, `usesSource` and `costConditions`, and a
cost beside `consumeItem`, because v1 treats those differently for an active selection or lists their notes in an order v2 cannot
reproduce. v1 matches the active effect by name, v2 by `hasEffect` (the effect key, which is the name, or its name). Accepted
difference: v1 disables an active row again, still ticked, on its first refresh while its cost cannot be paid
(`view.ts`, `check.disabled = !!actionBlocker`), so the player cannot untick it; v2 leaves it enabled, as v1 builds it. An item whose
last unit was used up keeps its active row, as in v1.

**`RollOption.matchingDice`.** `outgoingDamage.matchingDice: true` (a constant, like `combo`) makes a weapon damage roll carry
`damageRules.matchingDice`; the host already doubles the matching dice when it rolls the damage (it never edits a posted damage roll),
and the roll is blocked on a host without Sacred Resonance. It does nothing on other rolls. The host still names the entry it
creates "Sacred Resonance" by the option's label (a v1 string, left for the host cleanup).

**`RollOption.requiresRollOutcome`.** `event.roll.attackOutcome` is a new identity field of the roll context (`""` by default; `hope`,
`fear` or `critical` only on a damage roll). The roll owner sets it on a weapon damage roll opened from the chat card of the attack it
follows, as v1 passes the attack's outcome to the damage dialog; a damage dialog opened without an attack, and every other roll, leaves
it empty. v1's `requiresRollOutcome: "hopeOrCritical"` converts to the condition `event.roll.attackOutcome == "hope" ||
event.roll.attackOutcome == "critical"`. The field is optional in roll data sent to the host and has no effect on the wire.

**`RollOption.keepItem`.** A no-op on a roll option, as on a roll trigger: v1 reads `keepItem` only when a sheet action uses up a
consumable and consumes an option's item through `consumeItem` alone.

**Not delivered by G2d.** After-roll `rollDifficulty`, `damageRules` and `adjustDamage` stay blocked: no v1 behavior changes the
difficulty or the damage dice rules of a roll in chat or adjusts incoming damage from an after-roll rule, so there is nothing to
reach parity with (matching dice are a rule of the damage request, above). `RollOption.expendOn` and `extraHopeDie` are
delivered by G2e (below). `preserveEffect` is delivered by G3a's effect lifecycle ([Effect lifecycle](#effect-lifecycle-g3a),
`unlessOption`).

**Post-roll consequences.** A payment, an item and Fear changes of an after-roll rule commit with the change of the posted roll in
one G1 batch: a stale item, Fear or payment rejects the whole batch (409) and changes neither the roll, nor a sheet, nor Fear, and a
duplicate delivery is rejected by the roll claim (`AutomationBatchPostRollConsequencesTest`, and over HTTP in
`OnlineSessionServerTest.postRollConsequencesCommitWithTheRollChangeOrNotAtAll`).

### Effect lifecycle (G3a)

The effect lifecycle ends v2 effects a character holds and keeps resources bound to effects in step. It is the interface
the rest of G3, K and L build on. It runs on stored effect instances: an `applyEffect` the host committed is stored on the
holder's sheet as the effect definition without `duration`, plus `id`, `until` (the duration), `source`, `sourceActorId`,
`sourceKey` and `params` (`AutomationBatch.apply`). A v2 instance has a `key`; v1 instances have none and keep their v1 rules.
DM-managed (`dmManaged`) effects end only through the host's lifecycle, by their own `ends` and `while` (task K6, see
[DM custom effects](#dm-custom-effects-k6)); the browser's lifecycle leaves them to the host, since a player's save cannot
remove one.

**Effect data.**

| Field | Meaning |
|---|---|
| `ends: [{event, when?, count?, actor?, unlessOption?}]` | The effect ends on the `count`-th (default 1) `event` of its holder for which `when` holds (no `when`: every such event). Counts below `count` are kept on the instance as `endProgress {<end index>: n}`. `when` reads the event's scope (`eventScope` in `validate.ts`), the effect's `params` and the holder (`actor`), not the automation's declarations. `unlessOption` names a before-roll rule of the effect's own automation (by `presentation.optionId`, checked by the validator, code `reference`): the end does not count an event whose roll selected that option of this instance (its roll tag `option:effect:<instance id>:<option>`, or `option:effect:<instance id>:roll:<option>:<option>`). `actor: "source"` ends (an event of the actor that applied the effect, the instance's `sourceActorId`) are run by task K2's producer: only on `damage.after`, whose data is then `{damage: {severity}}` (see [Linked grants and source ends (K2)](#linked-grants-and-source-ends-k2)). |
| `while` (boolean) | The effect lasts only while this holds. It reads the effect's own scope: the resources its automation declares or binds (`resources.<id>`), its state, `params`, `gm`, `character` and the holder; there is no `event`. |
| `onlineCondition {id, iconId?}` | A map token condition shown while the effect lasts, as v1's `onlineCondition` (the host's `OnlineTokenConditions.actorConditions` reads the stored instance). `hidden`, `restrained` and `vulnerable` are built in: the effect must carry their name (`Hidden`...) and, if given, their icon (validator code `effect`; the batch rejects it too). |
| resource step `while` (boolean) | The shared pool of the resource holds 0 while this is false (v1 `whileEffect`). Only a resource with `pool` may have it (code `resource`). |

**Events and their producers.** Nothing host-bound comes before a visible roll: roll events are produced after the roll is
posted, and the damage events where damage is applied.

| Event | Data | Produced by |
|---|---|---|
| `damage.after` | `{damage: {amount, severity, markedHp, type}}`; `amount` and `severity` are 0 for a negated hit | the browser's damage application (`applyDamage` in `damage.ts`), after HP and costs are marked |
| `hp.marked` | `{marked: {count, damage, stress}}` | two kinds, each produced once per HP rise: `damage: true` from the browser's damage application, when the damage marked HP, with `count` the HP the damage itself marked (not HP an option's cost marked, as v1) and `stress` the Stress its costs marked; `damage: false` from the host for any normalized saved sheet change that marked more HP (`HostEffectLifecycle.afterChange`; a manual mark, an action's HP cost, the save that follows a damage application), with `count` the HP rise and `stress` the Stress rise of that change |
| `damage.dealt` | `{damage: {amount, type}}`: the posted damage total, `magic` for `magicdamage`/`spelldamage` | the host when the holder's roll tagged `damage` is posted (`HostEffectLifecycle.afterRoll` from the roll handler, every damage roll the holder's owner sends, as v1's `commitRollOptions` ended them once the dialog sent the roll; or from the host's transactional card-option roll, which does not pass through the roll handler). The roll is in chat before it runs: nothing waits on it |
| `attack.made` | `{roll}`; the host supplies `kind`, `tags` and `total` | the host after the holder's roll tagged `attack` is posted |
| `action.used` | `{action: {source}}`; `source` is the roll's label | the host after the holder's roll tagged `action` is posted |

`while` conditions and resource `while` conditions settle whenever the holder's state changes: in the browser from
`syncEffectDependencies` (so after every sheet change and render, as v1's level-based checks), on the host after every
normalized sheet change (`normalizeDeathChanges`, which also runs after every G1 batch) and after the roll events. Settling
ends effects whose `while` is false, repeatedly until none ends (an effect can require one that just ended), then sets to 0
every shared pool whose declaring resource's `while` is false.

**Interface.**

- Browser (`web/src/automation-v2/lifecycle.ts`): `endEffects(sheet, {event, data, rollTags?})` and `settleEffects(sheet)` change
  the sheet in place and return `{ended, zeroed, problems}`. Conditions are evaluated with `ruleCondition` in the effect's own
  `RuntimeSource` (`effect:<id>` from `sheetSources`, or the effect's `params` alone when it has no automation). The sheet is
  saved like any other sheet change (as v1 saves its own lifecycle removals).
- Host (`dmmt.online.automation.EffectLifecycle`): `end(sheet, actorId, Event, folds)`, `settle(sheet, actorId, folds)` and
  `rollEvents(roll)`, with `Event(name, data, rollTags)` and `Result(ended, zeroed, problems)`. `folds` builds the sheet's
  `PassiveStatFold`, whose `lifecycleCondition(sourceKey, effect, condition, event)` and `idlePools(problems)` evaluate in the
  same source scope as the browser (`HostEvaluator.evaluateLifecycleCondition`: the host subset plus a caller-supplied `event`
  root, `HostSubset.checkLifecycle`). `dmmt.online.HostEffectLifecycle.afterRoll` and `afterChange` are the producers; the
  caller saves the sheet in the store transaction of the change that produced the event.
- A condition that cannot be evaluated keeps the effect (or the pool) and is reported: on the damage report and the roll
  card line, in the host log for a sheet change (every later change would repeat it), and as a console warning from the
  browser's settling.

**Adding a field or event (G3b–g, K, L).** To convert a v1 field that ends an effect, map it in `SourceConverter.lifecycle`
(`convert-v1.ts`) to an `ends` entry on one of the events above, with a `when` over the event data, or to a `while`
condition; then flip the inventory row with `g3(...)` and add a field fixture and a v1/v2 parity test beside
`g3a-lifecycle.test.ts` (browser) and `HostEffectLifecycleTest` (host). A new event needs a producer at the place v1 checks
the field, in the browser and on the host: build the event data of its `eventScope` and call `endEffects`/`EffectLifecycle.end`
there, after the state change it reports and never before a visible roll. A mitigation option that keeps an effect (L,
`MitigationOption.preserveEffect`, `preserveAfterIncomingDamage`) is an `unlessOption` naming that option; L's producer passes
the selected options' tags as `rollTags`.

**v1 conversion.** `endOnDamage: n` becomes `damage.after` when `event.damage.amount > 0 && event.damage.severity >= n`;
`endAfterIncomingDamage` `damage.after` when `event.damage.amount > 0`; `endOnMarkedHp` `hp.marked` when
`event.marked.damage || event.marked.stress == 0` (v1 ends it when damage marks HP, and its host when another saved change marks
HP without marking Stress; v1's `hpMaintenance` receipt comes from a preserving mitigation option, which is L's
`unlessOption`); `endOnMarkedHpCount: n` `hp.marked` when `event.marked.damage && event.marked.count >= n` (v1's host never
ended it); a Brawler stance (F2) `hp.marked` when `event.marked.damage && actor.tracks.hp.marked >= actor.tracks.hp.max`
(v1 drops a stance only where damage is applied); `endOnDealtDamage` `damage.dealt`, with the `unlessOption` of the effect's own
option whose `preserveEffect` names the effect (one at most; one naming another effect, or on an effect without
`endOnDealtDamage`, is rejected); `endOnAttack` `attack.made`; `endOnAction` `action.used`; `maintainOnAction: id`
`action.used` with `unlessOption: id`. `tokenResource: id` becomes `while: resources["id"] > 0` (the effect's automation
binds the pool read-only unless the effect declares it), `requiresEffect: name` `while: hasEffect("name")` (both joined with
`&&`), an effect's `resources` its own pool declarations (as every v1 resource, the character pool of the ID), `whileEffect`
the resource's `while: hasEffect("name")`, and `onlineCondition` the effect's `onlineCondition` without `tokenId` (the host
sets that).

**Prepared modifiers (`Modifier.consume`).** v1 lists an effect's single-use roll modifier on a matching roll as a ticked,
free row ("<effect> - prepared", note "Ready - already used up") and removes it once the roll was sent; the effect ends with
its last modifier. It converts to an optional before-roll rule of the effect, on by default (`prepared-<i>`, label
`prepared`, `optionNote` "ready - already used up"), that adds the bonus and removes the effect by its key. It commits with
the roll's other options after the send (F1b). An effect with several modifiers, a gated prepared modifier or a stat
modifier is rejected (v1 removes only the used modifier and offers prepared rows without their gates).

**Differences from v1.** `damage.dealt` is produced by the host for a damage roll the holder's owner posts; v1's browser ended
`endOnDealtDamage` effects in whichever client sent the roll (a DM rolling for a player's character too). `hp.marked` is not
produced for a hit that marks no HP (v1's stance rule also checked full HP then). A
prepared option's roll tag is `option:effect:<id>:prepared-<i>`, not v1's `option:effect:<id>:<i>:prepared:<id>:<i>`; no
selector reads either.

**Not delivered by G3a** (task G3h delivered `surgeResource` and `fallbackEffect` and names the `unloadedWeapon` blocker, see
[Reusable G3 extensions](#reusable-g3-extensions-g3h)). `EffectDef.surgeResource` (Wild Surge marks a Stress and empties the pool when the pool passes 6 on
any roll and on a rest, then ends): it needs an effect end with consequences (proposed: an `effect.expired` rule of the
declaring source run by the lifecycle with the ended effect as `event.effect`). `EffectDef.unloadedWeapon` (the host's
reload debuff blocks attacks with one weapon): it needs a generic weapon block (proposed: a passive `weaponRestriction`
variant naming the blocked weapon, read by the attack blocker), and no catalog entry authors it. `Step.fallbackEffect`
(apply an effect when the step's resource is undeclared): it needs an expression that tells whether a pool is defined
(proposed: `hasPool("id")` in `evaluate.ts`, the host evaluator and the conformance fixtures).

### Ended effects, effect toggles and Fear (G3e)

These v1 fields convert onto existing steps; the host commit is the G1 batch (`removeEffect`, `applyEffect` and `changeFear`
operations), so the host has no code of its own for them.

| v1 field | v2 |
|---|---|
| `endEffect` on a sheet action, an effect's action or a roll option | a `removeEffect` of the effect's key (its name) after the rule's steps, as v1's `runAction`; an option's removal commits with the roll's other options after the send. On a host-run action (`hostOwned`, `chatBenefits`) it comes first, as v1's host removes it before applying the steps. DM-managed effects stay. A roll trigger's `endEffect` is G2b's. Rejected beside `check` (v1 never reaches it). The row of an option v1 shows as active (`RollOption.effect`) does not end it, as v1 skips the active selection. |
| `toggleEffect` on a sheet action | a leading `branch hasEffect(<key>, false)` (the second argument leaves out DM-managed effects, as v1 tests only others): `removeEffect` when active, else `applyEffect` (stacking `replaceKey`, as v1's `addEffect`); the cost is paid either way. |
| `giveFear: 1` / `removeFear: 1` on a roll trigger | `changeFear gain 1` / `require gm.fear >= 1` ("There is no GM Fear to remove.") then `changeFear clear 1`, committed with the rest of the trigger's batch against the campaign's live Fear (since task I5 a gain or clear applies to the live pool and a clear of more Fear than it holds is refused, as v1's host did; see [Special card actions and permanent effects (I5)](#special-card-actions-and-permanent-effects-i5)). Any other amount, both fields together, and the fields on a sheet action or option (v1 ignores them) are rejected. |
| `bloodAutomation` | nothing: v1's flag only made the client ask the host for its Blood capability; every v2 run is a host batch, which an older host refuses with its own "update the host" error. |

**Differences from v1.** A removal of an effect that already ended is a no-op (v1's host rejected an option roll whose prepared
effect had ended). A DM-managed effect of a toggled name is ignored by the toggle in both.
Fear removal is shown unavailable while there is no Fear (v1 failed on the click). The report lines are the generic ones
("gained 1 Fear", "cleared 1 Fear", "ended X", "gained X").

**Not delivered: `ActionDef.target`.** The browser has no snapshots of other characters, so `selectTargets` offers nobody
(see "Remaining gaps and backlog owners"), and `party` / `allActors` target everyone without a prompt, which `selectTargets` cannot
express (it always asks). Proposed reusable extension: a host-resolved target set for an action (`party`, `allActors`, or one
chosen ally from the identities the sheet already has) applied by the host batch, plus a `selectTargets` mode that offers
identities without snapshots; K's host-linked actor data is the snapshot half (specified, not built, under
[Linked grants and source ends (K2)](#linked-grants-and-source-ends-k2)).

### DM custom effects (K6)

The DM effects dialog (`DmEffectsDialog`) builds an effect from typed presets; the host (`DmCustomEffects.create`) stores it on
each selected character as a **typed v2 instance** on existing primitives. `DmCustomEffects.createV1` still builds the v1
instance (kept for saved effects and for the presets below that stay v1), and `DmCustomEffects.toV2` turns it into the v2 instance;
`convertV1DmEffect` (`convert-v1.ts`) builds the same JSON from a stored v1 instance (shared fixture
`src/test/resources/daggerheart/automation-v2/dm-custom-effects.json`, asserted by `DmCustomEffectsV2Test` and `k6-dm-effect.test.ts`).

| v1 | v2 instance |
|---|---|
| `name`, `kind`, `until`, `text`, `id` | `key` and `name` (the name), `kind`, `until`, `text`, `id`; `stacking: "stack"` (the DM's **Replace** option replaces by name, as v1) |
| `dmManaged: true` | kept on the instance as its protection marker (host-stamped, never authored; the converter rejects it on an effect a source applies) |
| `modifiers` (stat, roll) | effect rules `modifiers-<i>`: passive `modify`, `hpSlots`/`stressSlots` a source-lifetime `grant` of `hp`/`stress` (folded into the track capacity by the browser and `DmCustomEffects.reconcileCapacity`), roll modifiers automatic before-roll `rollModifier` rules (`magicdamage`/`spelldamage` select the roll by that exact tag, `source:<tag>`) |
| `rollOptions` (host-owned) | optional before-roll rules `option-<id>` (`rollModifier`, `dualityDice` advantage/disadvantage, `spend` costs, `defaultOn`, the effect's `selectionGroup`) that commit after the send like any option |
| `actions` (host-owned resource actions) | action rules `action-<id>`: `spend` costs, then `change` (`clear`/`mark`/`gain`, Hope cleared down to 0 as v1's host) |
| `dmUsesRemaining`, `dmUsesMax` | the number state `dmUses` (`initial` the remaining uses, `max` the total) and `while: state.dmUses > 0` |
| uses spent by the selected option or action (no `dmConsumeOnRoll`) | each option and action rule starts with `require state.dmUses > 0` ("This effect has no uses remaining.") and ends with `setState dmUses = state.dmUses - 1`; the options share one selection group, so a roll spends one use, as v1 |
| `dmConsumeOnRoll: <tag>` | an automatic after-roll rule `dm-use-on-roll` (`presentation.noReport`, description "Expires after <roll> rolls") whose condition is v1's matching (`event.roll.hasDuality` and the tag, or for a damage tag a non-Duality roll tagged `damage` and the tag); options and actions then spend no use |

**Lifecycle and protection.** The use state is written by the option, action or after-roll rule's own batch (the instance is
unchanged, so `DmEffectProtection` accepts it); the host's effect lifecycle settles `while` after the batch and removes the effect
with its last use, as v1's `DmCustomEffects.consume`. Every v1 protection holds: the runtime reads `dmManaged` as a protected
effect (`hasEffect(key, false)` ignores it, stacking and `removeEffect` keep it), the batch refuses to remove or replace it (403),
and a saved sheet that adds, changes or drops it is refused except at its rest expiry; scene/session expiry and DM removal are
unchanged. Host reads go through the P4 accessor: `DmCustomEffects.isV2`, `usesRemaining` (the saved `dmUses`, else its declared
initial value) and `usesMax`, which the DM dialog shows. The v1 host paths (host-rolled DM options in `resolveCardOptionRoll`,
`DmCustomEffects.consume`/`matchingRolls`, the plain-roll refusal of a DM option tag) apply only to v1 instances.

**Refused (named blocker).** A damage **mitigation** preset converts since L3 (see that section) and a **penalty die** (`-1d6`,
in a roll modifier or a roll option) since M3b, as subtracted `rollModifier` dice ([Subtracted dice](#subtracted-dice-m3b)). Two
damage modifiers that differ only in their damage tag (v1 applies only the first) are still refused: since task M3 the host no
longer stores a v1 instance, so `DmCustomEffects.create` refuses the definition with a visible message (`v2Blocker`), and
`convertV1DmEffect` rejects it.

#### Subtracted dice (M3b)

`rollModifier.dice.subtract: true` subtracts the dice from the roll instead of adding them. It is the v2 form of a v1 penalty die,
a roll modifier or roll option whose `dice` start with a minus (`-1d6`, `-d6`; v1's `signedDice`), and it behaves exactly like v1's:

- **Roll formula and breakdown.** The roll owner writes the dice as a negative term: the contribution's expression is
  `<value>-<count>d<sides>` (`0-1d6`, labelled like any contribution of the rule: the source name for a passive roll modifier,
  the applied label for an option), the roll's expression ends in `-1d6`, and the option row and the DM effect's badge show
  `-1d6`. A `bonus` keeps its own sign (`-1d6+2` subtracts the die and adds 2), as v1's `signedDice`; a count of 0 adds only the
  bonus.
- **Host.** The host rolls the term as any subtracted die (a negative face that lowers the total, like a disadvantage die); no
  host step reads `subtract`, and there is no round trip before the roll.
- **Edits.** A posted-roll edit sees the die as `event.roll.dice[].pool == "subtracted"`, so `editDice` cannot reroll, double,
  set or remove it unless the step has `anyPool` (v1's luck charm), and damage dice selection and maximizing skip it, as v1.
- **Context.** Only a before-roll rule subtracts dice; an after-roll `rollModifier` (added to a roll in chat by the host) cannot,
  and the host batch refuses a posted-roll `rollModifier` with `subtract` (unknown field).
- **Conversion.** `convert-v1.ts` converts a minus-led `dice` of a v1 roll modifier or roll option to `subtract: true` (with the
  rest of the pool unchanged) and refuses one beside `diceByLevel`, `diceByFeature`, `diceConditions` or `dieSizes`
  (`v1-unsupported`: v1 signs each replacement pool on its own). `DmCustomEffects.toV2` writes the same dice.

**Differences from v1.** A v1 DM option was rolled by the host (`hostOptions`), which checked the option's contribution; a v2 one
is part of the player's ordinary roll and its use and costs commit after the send (no host round trip before the roll). Roll
expiry runs in the holder's browser after the roll is visible (v1's host spent it while posting the roll), like every automatic
after-roll rule: it runs only while the rolling sheet's view is open (`SheetBus.v2RollPosted`), so a roll whose sheet view was
closed before the host broadcast it spends nothing. A transactional roll (one with v1 host-owned options) is broadcast before the
host answers, so the sheet records the roll before sending it (`sendRoll`) and its automatic triggers still run. Moving roll
expiry to the host would need host-run after-roll rules, which no v2 primitive provides. The roll that spends the last use no longer removes the effect in the same message: the
lifecycle removes it when the spend commits.

### Chat follow-ups, extra Duality dice and option dice (G2e)

**`Rule.followUp`.** An action or after-roll rule with a chat report may name another action rule of the same source that is
offered in the chat (`trigger.visibility` `chat` or `both`; validation codes `context` for a before-roll, passive or event rule
and for a rule with `presentation.noReport`, `reference` for an unknown rule, the rule itself or a sheet-only action). The sheet
adds `followUp: {rule, source}` to the run's report (`V2Report`, the batch's `reports[]`), `source` being the instance key of the
run that produced the report. The host resolves it against that run: a run of the batch from that source whose rule (read
through its source's v2 automation, `SourceAutomation`) declares that `followUp`, and the named rule is a chat action of the same
source; otherwise it rejects the batch (400). Two instances whose rules declare the same follow-up each get their own source. It attaches the result to that report's chat
message as v1's `actionFollowUp: {name, id, label}` (the source's name, the rule ID, the rule's label) plus `source` (the
instance key) and `rule`. The chat card shows a v2 follow-up's button with the rule's `texts.chatButton` (else its label),
disabled with the rule's blocker, and a click runs the rule on the sheet (`v2FollowUp`, `bus.v2FollowUp`); a follow-up without
`source`/`rule` is v1's. Additive: an older host rejects the report field, an older client ignores the two new fields (and finds
no v1 action of that ID). v1 `followUpAction` converts to it (the follow-up must be a chatOnly action roll, as v1's host
requires); v1 `chatDamage` converts to a generated chat action rule `<rule>-chat-damage` (`label` "Damage", `texts.roll`
`{source}`, `noReport`, one `requestDamage {spell: true, damageType: magic unless typed}`), which `followUp` names, as v1's
`actionDamage` button opens the spell damage dialog titled by the source and pays nothing. v1 attaches either only to the report
of an action its host runs (hostOwned, target, check, chatBenefits) or a roll trigger, so the converter rejects it elsewhere, and
rejects both on one rule (v1 shows two buttons; a rule has one follow-up).

**After-roll `dualityDice extraDie`.** After a roll, `extraDie` takes `die` (`hope` or `fear`) and no `size`; the host rolls the
die and keeps the higher (see the posted-roll table). Before a roll it keeps its `size` (and stays blocked by the roll dialog).

**Option dice (`RollDie.option`, `optionTag`).** A v2 roll option whose tag a rule of its source reads (`optionTag("<id>")`)
carries the tag on its roll contribution (`RollContribution.option`); the host copies it onto that contribution's breakdown
entry (`option`, by label, the first untagged entry; an invalid tag is ignored), and `event.roll.dice[].option` reads it. Roll
data sent to the host may carry `dice[].option` (a string of at most 600 characters). As in v1, options of cards, items and
effects tag the roll (`option:<key>...`); a feature's option tags it too, but only when a rule of the feature reads the tag, so
every other roll keeps v1's tags. v1 `RollOption.expendOn` (read by v1's host only for an item's top-level option with
`requiresResource`) converts to an automatic, `repeatable` after-roll rule `<rule>-expend` on any roll that carries the option's
tag: a `forEach` over `event.roll.dice` collects `die.option == optionTag(id) && die.face == N`, and when any matches the pool is
set to 0 with v1's line as the report. A matching Hope or Fear die never counts, as v1 matches the option's own breakdown entry.
An automatic repeatable run that staged nothing is neither committed nor reported. v1 `RollOption.extraHopeDie` (read by v1's host
only for a `hostOwned` option) converts to an automatic after-roll rule `<rule>-extra-hope-die` on the option's tag:
`dualityDice extraDie hope`, then the dismiss pool set to 0 with v1's line when the resource is empty. It does not run on a repeat
of the roll (tagged `reroll`): the repeat copies the option's tag but pays nothing, whereas v1's host charges the option again.
A repeat keeps each contribution's `option` (`rerollRequestFor`), so the expend check runs on it as v1's host does.

**Automatic rule order.** When automatic after-roll rules of a roll change its dice or outcome (`dualityDice` other than
`repeat`, `editDice` of the event roll, `rollOutcome`), the sheet commits every rule that changes the posted roll first (with
their flat modifiers, one batch per roll reference as G2a requires), waits for the host's update of the roll
(`V2SheetOptions.rollUpdated`, fed by the client's `rollUpdate` messages through `SheetBus.deliverRollUpdate`; at most 15 s), and
then runs the other automatic rules on the changed roll, as v1's host applies its roll changes before anything reads the outcome.
The wait comes after the roll is in chat. Without dice or outcome changes, every automatic rule commits together as before.

**`requestRoll.weaponEffect`.** With `weapon`, it names the key of an effect a top-level `applyEffect` step of the same rule
applies; `weapon` is then an action rule of that effect's automation with a top-level `requestDamage` of literal dice
(validation `value` without `weapon`, `reference` without such a step). The requested attack carries that damage as its feature
weapon and is tagged `v2weapon:<source>:<rule>` and `v2weaponEffect:<URI-encoded key>`; its chat Damage button runs the rule
on the newest applied effect of that key the source applied, as v1 opens the pending effect's damage by the source's name. v1's
pending-effect attack damage converts to it (the first damage action of the first effect with one).

**`RollOption.damage`** is a documented no-op: neither v1's sheet nor its host reads a roll option's damage.

### Dice selection, dice of a pool and damage rerolls (I4b)

**`selectDice {prompt, roll, where?, min, max, maxLimit?, as}`.** The player picks dice of a roll in a dice picker
(`Interactions.selectDice`, `DiceRequest`): each selectable die is a toggle showing its size (`dN`) and face, a die that does not
count toward the total is marked discarded, and the prompt is shown above them (the layout of v1's roll-modification dialog). With
`max` 1 a new pick replaces the old one. The step binds the picked positions in `roll.dice` (`die.index`) in ascending order, a
`{array: number}` of at most `max` (`maxLimit` with an expression maximum, at most 1000). `where` (a boolean with `die` in scope)
filters the dice; without it every die is selectable, the Hope and Fear dice included. Fewer selectable dice than `min` fail the run
before anything is asked, with diagnostic code `nodice`; an answer outside the selectable dice or the bounds fails it with
`interaction`. The pick is a local dialog: in an after-roll rule it runs after the roll is in chat and before any host round trip of
the rule. Pair it with an `editDice` of the same roll whose `where` is `contains(results.<as>, die.index)`. A `spend` after it must not
read its result (the sheet's cost preview does not run the picker). Validation: `roll` must be a `roll`, bounds as for `choose`
(`Dice maximum must be at least the minimum`), and `selectDice` is not allowed in passive or claim rules.

**Rules with nothing to pick or edit.** A dry run (the chat card's availability check) that fails with `nodice` at a `selectDice`
or at a posted-roll `editDice` that matches no die leaves the after-roll rule off the chat card, as v1 hides its dice triggers when
no die qualifies (`damageDiceBelow`, `rerollResourceDice`). Any other blocker still shows the rule disabled with its reason.

**`editDice.anyPool`.** A posted-roll edit may select Combo Strike and subtracted dice when its step says `anyPool: true`; the
operation carries the flag, the host matches it against an authorizing step with the same flag and edits such dice
(`PostedRollEdits.editDice` with `anyDie`, as v1's luck charm). The Hope and Fear dice stay with `dualityDice`.

**`rollModifier.diceResource`.** A before-roll rule's dice contribution names the pool its dice belong to. The roll owner writes
v1's note `{label: "Dice resource", impact: <pool>}` on the contribution (`diceResourceNotes`), the host keeps contribution notes on
the breakdown entry as it does for v1 options, and the roll owner reconstructs `event.roll.dice[].resource` from it, so after-roll
rules of any source (not only the source of the option, unlike `optionTag`) find the pool's dice; v1's readers (the chat card's
`rollContext` and the host's `WarriorAutomation`) read the same note. Validation code `context` outside a before-roll rule or without
`dice`. Roll data sent to the host may carry `dice[].resource`.

**`outgoingDamage.rerollBelow`.** A number value evaluated when the option is staged (`V2RollStage.rerollBelow`, the largest over the
staged options). The roll dialog sends a weapon damage roll with `damageRules.rerollBelow` set to the largest of that and v1's
selected `rerollBelow`/`rerollBelowProficiency` values, as v1 does; the host already rerolls every damage die below it once while it
rolls, so no host change and no extra round trip before the roll. A host without damage-die rerolls blocks the roll with v1's
message. Other rolls ignore it, as in v1.

**v1 conversion.** `RollTrigger.damageDice` (`reroll` or `double`, with `damageDiceBelow`) becomes a leading `require` of a damage
roll ("Select dice from a damage roll.", v1's host check), a `selectDice` before the costs (v1's dialog text as prompt; damage dice
that are not Combo Strike or subtracted dice, and with `damageDiceBelow N` only faces above 0 and below N; any number to reroll,
exactly one to double), then after the costs an `editDice` of the picked dice. `rerollAnyDie` (with `damageDice: reroll`) picks
exactly one die of any roll. Neither offers a die a feature maximized (pool `maximized`, task H1): it has no face in the
message, v1 never lists it, and `editDice` refuses it. With `rerollAnyDie`, a `forEach` over `event.roll.dice` collects the picked die's pool, and a picked Hope or Fear die is
rerolled by `dualityDice reroll`, any other die by an `anyPool` edit. `rerollResourceDice` becomes a condition (an attack or damage
roll) and an `editDice` reroll of `die.resource == <pool> && die.face == 1`. `RollOption.diceResource` becomes
`rollModifier.diceResource`; `rerollBelow` and `rerollBelowProficiency` become `outgoingDamage.rerollBelow` (a constant, or
`actor.stats.proficiency`). Accepted differences: the host's report lines use the generic "Rerolled die N" and "Roll total" (v1:
"Rerolled damage die N", "Damage total", "Rerolled Slayer Die"); a picked Hope or Fear die of the luck charm reports the Duality reroll
line; v1's host refused Slayer Dice that are not d6s, v2 rerolls a pool's ones whatever their size; a damage trigger without
`damageDiceBelow` is also left off the card when the roll has no selectable die, where v1 opened an empty dialog.

### Consumables and tokens (G3d)

`ActionDef.portions`, `layerRoll` and `selectedAmount` convert onto existing primitives; `castTokens` and `spentTokenDamage` do not.

- **`portions: "<pool>"`** (consumables only, sheet actions only, a pool the item declares). v1's `useConsumableUnit` keeps the unit
  while the pool is above 0 after the action was paid and uses it up when the pool is empty; using up a unit (by any action without
  `keepItem`) first refills every portion pool of the item's `actions` to its initial value, then drops an emptied stack. It becomes
  a `branch` on `resources["<pool>"] <= 0` around `change set <pool>` (one per portion pool, to the pool's initial value) and
  `consumeItem`; an action without `portions` runs the refills and `consumeItem` unconditionally, `keepItem` neither. The pool
  writes and the quantity change are operations of the action's one G1 batch, so they commit (or are rejected as stale) together.
  The host's `consumeItem` leaves the row at quantity 0, which the sheet shows as "None left"; v1 removes it.
- **`layerRoll: "<pool>"`** (a host-owned action without an action roll, the only form v1's host rolls; beside no other roll, step,
  report, cost on the pool, or target). The run rolls `resources["<pool>"]` d6 with a `roll` step, clears one layer when any die is 5 or
  higher (reporting "Attack fails; one layer is destroyed. N layers remain.") and every layer otherwise ("All dice were 4 or lower:
  take the damage and <required effect> ends."), and has an empty-pool blocker. The effect that carries the layers ends through its
  `tokenResource` condition (`while resources[pool] > 0`, [effect lifecycle](#effect-lifecycle-g3a)). The roll is a `roll` operation
  of the batch, shown with the action's report in the commit that writes the pool: the result decides the pool, so the roll and the
  change are one host transaction (nothing waits on the host before a visible roll; v1 posted a separate feature roll card).
- **`selectedAmount`** is set by the sheet and the host to the chosen amount, replacing any authored value; beside `selectAmount` it
  converts to the same rule as without it (`results.amount`). Without `selectAmount`, or with an `{amount}` text, it is rejected.
- **`castTokens` / `spentTokenDamage`** (Unleash Chaos) stay unconverted. v1's host stores the spent amount on the cast roll message
  (`spentTokens {key, amount}`) and the matching trigger's damage reads it for exactly that roll, even after a later cast. A v2
  requested roll carries no per-roll data an after-roll rule can read, and a source state slot would be overwritten by the next cast.
  Proposed reusable extension: `requestRoll {record: {<name>: NumberValue}}`, stored by the host on the roll message (bounded
  integers, keyed by source and rule) and read as `event.roll.recorded.<name>` by the after-roll rules of that source (a new
  `RollData` field in the TS and Java validators, `evaluate.ts`, the host evaluator and the conformance fixtures), after which the
  cast is `requestAmount` + `requestRoll {record: {tokens: results.amount}}` + `spend` and the damage trigger a `requestChatRoll` of
  `event.roll.recorded.tokens` d10. Unleash Chaos is also held by `session` resources (L2). Task G3h did not build the record
  primitive (see the blocker under [Reusable G3 extensions](#reusable-g3-extensions-g3h)).

### Reusable G3 extensions (G3h)

Task G3h builds the reusable extensions earlier G3 subtasks proposed. Converted rows: vowkeepers-panoply (`equipEffect`),
seraph-divine-wielder-specialization and bard-troubadour-mastery (`usesOverrides`), wild-surge (`surgeResource`); the floor is 762
(758 after G3b2, plus these four). G3c raised it to 763 and task K5 to 765 (the Beacon of Despair and Reinforced armor entries).
rogue-syndicate-mastery (`usesOverrides` beside L's mitigation) and warrior-call-of-the-slayer-mastery (`fallbackEffect` beside I's
`partyDowntime`) now convert those fields but stay held by their other owners.

**Watch rule producer (the interface K5's `armorFullEffect`/`armorHalfEffect` reuse).** A `watch` rule runs when its trigger
`condition` crosses its `edge` between the sheet as it was and as it is (`enter`: false then true, `exit`: true then false), in
sheet and rule order; a source absent from one of the two states reads its condition as false there (a source that left the
sheet still runs its `exit` rules, from its previous copy). Only the watched state crosses an edge: the previous sheet is read
with the *current* definitions of the rows (by `instanceId`) and effects (by `id`) both states hold (`withCurrentDefinitions`
in lifecycle.ts and `EffectLifecycle`), so a catalog refresh that switches a source between v1 and v2, or changes its rules, is
no edge (v1's `sameArmor`). Its rule `condition`, if any, must also hold when it runs. Every watch
rule runs on exactly one side:

- *Host-applied* (`isHostWatch` in lifecycle.ts, `SourceAutomation.isHostWatch`): every step is an `applyEffect` without `target`
  or effect `bindings`, or a `removeEffect` without `target`. `HostEffectLifecycle.afterChange` runs them first on every
  normalized sheet change (every sheet save and every G1 batch, through `normalizeDeathChanges`; previous = the stored sheet), with
  `EffectLifecycle.watch(sheet, previous, actorId, folds)`, then the G3a events and settling. The conditions are evaluated through
  `PassiveStatFold.hostWatches()`/`watchCondition` in the source's scope (host subset, no event). `applyEffect` stores the effect
  exactly as the G1 batch does (`AutomationBatch.apply`: the definition without `duration`, plus `id` `watch-<uuid>`, `until`,
  `source` = the source's name, `sourceActorId`, `sourceKey`, empty `params`), after removing what its `stacking` replaces;
  `removeEffect` removes every non-DM-managed effect of the holder with that key (a v1 effect by name), as the runtime does, or
  with `removeEffect.fromSource: true` only those the running source applied (their `sourceKey`). Problems are logged and keep that
  rule from running.
- *Browser-run* (every other watch rule): after each saved local change, the sheet's synchronizer (`SheetSave.onSaved`, wired by
  `v2HostSheetOptions` as `v2WatchSaves`) hands the sheet the change started from to `v2WatchRules` (v2-sheet.ts), which takes the
  transitions from `watchRuns(before, after)` (lifecycle.ts) and runs each rule without interactions on the current sheet, committed
  through the G1 batch as its own request with its report. A read-only sheet, or one without a commit path, runs none. After a
  merged save conflict the change starts from the host's sheet it was merged onto, so an edge is not crossed twice.

Neither side runs anything before a visible roll: watch rules react to saved sheet changes only. The browser's listener runs in a
later task after the flush resolved (a roll awaiting the flush never waits for it), and `watchRuns` returns at once when neither
sheet holds a browser-run watch rule (`holdsBrowserWatch`, a scan before any source is built); otherwise the unchanged sources
reuse their validation, since the previous sheet carries the current automation objects.

**`equipEffect`.** v1 (host only, `ArmorFeatureRules.normalize` on every save) adds the effect when the armor becomes the equipped
armor (a different armor, or none, was equipped before) unless an effect of that name is held, and removes the effect it added
while another armor or none is equipped. It converts (armor only, else `v1-ambiguous`) to two host-applied watch rules on
`equipped("armor", source.id)`: `equip-effect` (`enter`, condition `!hasEffect(<name>)`, `applyEffect` with stacking `stack`) and
`unequip-effect` (`exit`, `removeEffect` of the key with `fromSource`, so only the effect the armor applied goes, as in v1). `source.id` is the armor row's catalog ID on both sides (`sheetSources`,
`PassiveStatFold.prepare`), and `equipped` compares catalog IDs, so the row must be catalog-linked (rows copied from the compendium
are). `ArmorFeatureRules` reads only a v1 armor's fields (through `SourceAutomation`); a v2 armor still counts as equipped armor
automation there, so an Oathbound effect v1 added before the entry became v2 stays until the armor is unequipped.

**Reactive armor (task K5).** v1 `ArmorFeatureRules.normalize` keeps three effects in step with the Armor track on every saved
sheet; each converts (armor only, else `v1-ambiguous`) to host-applied watch rules on the equipped armor's track, applying with
stacking `stack` and removing with `fromSource`:

- `armorHalfEffect` (Beacon of Despair): `armor-half-enter`/`armor-half-exit` on `equipped("armor", source.id) &&
  actor.tracks.armor.max > 0 && actor.tracks.armor.marked * 2 >= actor.tracks.armor.max` (v1 `on >= (slots + 1) / 2`).
- `armorFullHeldEffect` (Reinforced): `armor-full-held-enter`/`-exit` on the same with `marked >= max`.
- `armorFullEffect` (Last Bastion): `armor-full-enter` (the same `enter`, rule condition `!hasEffect(<name>)`, so ending the
  effect while the track stays full does not recreate it) and `armor-full-exit` on `equipped("armor", source.id)` (the effect goes
  with its armor).

Differences from v1: the rules react to the transition, v1 re-added a half/held effect on the next save while its state held
(a player's manual removal now sticks until the state is left and entered again); the Last Bastion effect also ends when another
armor with automation is equipped (v1 ended it only when no armor with automation was equipped). `ArmorFeatureRules` keeps an
effect it added before the entry became v2 while its state holds and drops it when it ends. The Last Bastion entry itself stays
held by `EffectDef.mitigation` (task L): its `armorFullEffect` carries a v1 `mitigation`, which does not convert yet.

Blockers (v1 stays): `zeroHopeClearArmor` needs the clear to run on the host for every Hope drop (v1 normalizes every stored
sheet), but a host-applied watch rule admits only literal `applyEffect`/`removeEffect`, and a browser-run one would miss host-made
Hope changes. Proposed extension: admit a literal `change` step (a core track, no `target`, literal `clear`/`gain` amount, clamped
as the G1 batch does) in a host-applied watch rule, applied by `EffectLifecycle.watch`; then Last Light Engine is a watch rule
on `actor.tracks.hope.current == 0` (`enter`). v1 clears only when the same armor was equipped in the previous stored sheet
(`sameArmor`) and its Hope was above 0, so the rule must not fire on a first save, on a new sheet or when the armor was just
equipped: the producer needs the previous state of the watched condition's source to be known (the source held and runnable
before), not read as false, which `withCurrentDefinitions` now guarantees for rows saved without an `instanceId`, and the
condition must read both the armor and Hope (`equipped("armor", source.id)` and `actor.tracks.hope.current == 0` crossing
together, with the armor already equipped before the change). `overflowHope` is a hook on every Armor
clear (a `change clear` of the Armor track, rest repair, damage rewards on the browser and the host) that needs the *requested*
amount, which no sheet state or event carries. Proposed extension: an `armor.cleared` event (`event.armor.requested`,
`event.armor.cleared`) emitted by each of those paths for the actor, with the equipped armor's rule `condition:
event.armor.requested > event.armor.cleared` running `change gain hope` for the armor's Hope amount.

**`counterMax {source, counter, max}` (v1 `usesOverrides`).** While its source is active, the counter `counter` of the source whose
legacy usage key is `source` allows at least `max` uses. Readers: the runtime's `use` step and `counterView`
(`counterOverride(ctx, source, counter)`, over the context's active v2 sources; `RuntimeSource.legacyKey` names a source), v1
`usesMax` (engine.ts, for a v1 source's uses: the `source` counter), the host's `effectiveFeatureUses` (the copy it reads, plus
`PassiveStatFold.counterOverride` over the stored active v2 sources) and `SourceAutomation.V2.counterMaximum`. The runtime also
reads the active v1 sources' `usesOverrides` for a v2 source's `source` counter (`RuntimeContext.legacyUsesOverrides`), so a mixed
v1/v2 sheet keeps the override either way. The G1 batch takes the browser's `use.max`, which already includes it. v1 `usesOverrides`
converts each entry to a `counterMax` of counter `source` (keys must be `feat:`/`card:`/`weapon:`/`armor:`/`item:<name>`, values
whole numbers from 1).

**Effect consequences: `effect.expired` (v1 `surgeResource`).** When the lifecycle ends a v2 effect (an `ends` entry or `while`,
browser `endEffects`/`settleEffects`, host `EffectLifecycle.end`/`settle`; cause `"lifecycle"`) or a rest ends it by its duration
(browser `applyRest` through `expireForRest`; cause `"duration"`), each `effect.expired` event rule of the effect's own automation
whose condition holds (in the effect's scope, `event.effect {key, kind, cause}`) is applied by the lifecycle itself, before the
effect is removed. Its steps may only be (validator code `context`, `isExpiryConsequence`): `change` without `target`/`as`, with a
literal amount or `"all"`, of `hp`, `stress` or `armor` marks (`mark`, `clear`, `set`, capped by the slots), of Hope (`gain`,
`clear`, `set`), or of a shared pool the effect declares or binds (`set`, `gain`, `clear`, `mark`; never below 0); and `report`
without values. Report lines are posted: on the roll card (host `afterRoll`, instead of the plain "ended" line), the damage report,
the rest report, with a saved change on the host (`HostEffectLifecycle.afterChange` returns them, prefixed with the character's
name, and `normalizeDeathChanges` adds them to its reports, which a G1 batch posts with its own message and a sheet save posts as an
"Effect ended" message), or, for the browser's own settling (`syncEffectDependencies`), as an "Effect ended" action report the
sheet view posts (`queueLifecycleReports`/`takeLifecycleReports`). Scene and session ends do not produce `effect.expired` yet. v1 `surgeResource: <pool>`
converts to `while: resources[<pool>] <= 6` (joined with the `tokenResource` part) plus the write-bound pool and two rules:
`surge-exceeded` (cause `lifecycle` and the pool above 6) and `surge-rest` (cause `duration`), each reporting v1's line, marking a
Stress and setting the pool to 0, as v1's `finishForms` and `applyRest` did.

**`hasPool(id)` and `Step.fallbackEffect`.** `hasPool` is true when an active source defines the character pool `id`: a v1 resource
definition (v1 `resourceDefinitions`) or an active v2 shared pool (`groupMembers` in runtime.ts, `PassiveStatFold.poolKeys` on the
host). v1 `fallbackEffect` on a step (v1 applies the effect instead of the step when no active source defines the step's resource)
converts to `branch hasPool("<resource>")` with the step in `then` and an `applyEffect` of the fallback in `else`; on a core track
it is rejected (`v1-resource`), on an effect step `v1-ambiguous`.

**Differences from v1.** The watch rules run where the host normalizes a change (saves and batches), not on every store write (a
compendium add to carried gear equips nothing). A browser-run watch rule sees saved local changes, not host-side changes. The
"exceeded 6" line of a surge a batch's settling ends is posted with that batch's message, not on the roll card. A v2 `counterMax` on any active source (armor, weapons, cards, items, effects) raises a v1 feature's uses on the host
too, where v1's host read only features. On a mixed sheet a v2 `fallbackEffect` step whose pool only a v1 source defines fails
visibly ("Resource unavailable"), as every v2 binding of a v1-only pool does.

**Not delivered (named blockers).**
- `requestRoll {record}` (`ActionDef.castTokens`, `spentTokenDamage`): the requested roll must carry per-source data through
  `V2RollRequest`, the roll request and the host's roll message to the posted roll, and `event.roll.recorded` needs typing (the
  expression types have no open-keyed record, so its names must be typed per source from that source's `requestRoll` records),
  plus host validation and conformance fixtures. Unleash Chaos, its only user, stays held by L2 (`session` resources), so no row
  would move; the proposal under [Consumables and tokens (G3d)](#consumables-and-tokens-g3d) stands.
- `EffectDef.unloadedWeapon`: no catalog user; only the host creates the reload debuff and the browser's attack blocker reads it by
  weapon name, so converting it needs a generic weapon block read by both attack blockers (G3a's proposal, a passive
  `weaponRestriction` variant naming the blocked weapon).

### Special card actions and permanent effects (I5)

Task I5 converts v1 `ActionDef.specialAction` (resolved by kind by v1's host, `SpecialCardActions.apply`) and the stored v1 Vitality
effect (`EffectDef.vitality`, `vitalityTotalChanges`). Floor 769 (767 after I3 and H1, plus Mass Disguise and Night Terror).

**New reusable primitives.**

| Primitive | Contract |
|---|---|
| `startCountdown {name, start, values?}` | Runtime operation `{type: "startCountdown", source, name, start}` (name already formatted). `AutomationBatch` collects it (`Result.countdowns`); `handleAutomationBatch` adds each with a new ID to the campaign's countdowns, saved in the batch's store transaction (`CampaignStore.saveSheetsResultsAndCountdowns`, the `$countdowns` journal entry v1's special card action used) and broadcast with the Fear. Refused in a claim batch. |
| `requestChatRoll.values` | Substitutions for the consequence's placeholders other than `{result}` (which stays for the host's total), evaluated when the step runs and formatted like `report.values`. Requires `consequence`; a `result` key is rejected. Without `values` the consequence may still only hold `{result}`. |
| `requestChatRoll.host: true` | The host rolls and posts the roll with the run's commit instead of the roll owner posting it first: the runtime emits a `hostRoll` batch operation `{source, label, count (1-1000), sides, bonus?, damage?, consequence?}`, `AutomationBatch` collects it (`Result.hostRolls`) and `handleAutomationBatch` rolls it and adds its roll card (`hostRollMessage`: v1's feature roll card, tagged `damage`/`damage,magicdamage`, the consequence under the source row's name) to the batch's messages, saved in its transaction. A refused batch posts nothing. The consequence may also read `{fear}`, the GM's Fear after the batch. Action rules only; a plain pool (no `spent`, `base`, `keep`, `minimumCount` or `action`; `sides` required). This is the one round trip before the roll v1's host-run special actions also had. |
| `changeFear` (host) | A `gain` or `clear` applies to the campaign's live Fear (gain capped at the maximum); a `clear` of more than the live pool is refused (409), as v1's host refused it. `before`/`after` are the browser's view and must be consistent with each other; they are no longer compared with the live pool (GM Fear is shared state others change constantly). `set` is absolute. G3e's `giveFear`/`removeFear` keep v1's behavior (v1 gave Fear up to the maximum and refused to remove Fear the pool lacks). |
| effect `duration: "permanent"` | Stored as `until: "permanent"`. Never expires; the runtime (`dispatch.ts`, `protected`), `hasEffect(key, false)` (browser and `SheetQueries`), host watch removals (`EffectLifecycle`) and the batch (`removeEffect` and a replacing `applyEffect`, 403) treat it as protected like a DM-managed effect. A permanent effect has no `ends` or `while` (validator code `effect`; the batch refuses it too). The sheet's Effects list shows it as "Permanent (edit mode removal)" and removes it only in edit mode (`removePermanentEffect`, permanent-effect.ts), reversing its `permanentGrants`. |
| `grant {lifetime: "permanent", record}` | `stat` `hp` or `stress`, `amount` a whole number 1-100, `record` an effect handle held by the acting character. Operation `{type: "grant", source, stat, lifetime, amount, holder, effect}`. The host requires the record effect on the acting character, `until: "permanent"` and applied by the same source (so normally earlier in the same batch); it adds the slots, raises `total` to at least the slots and appends `{stat, slots, total}` (how much the total rose) to the effect's `permanentGrants` (at most 16). Edit-mode removal subtracts the slots (never below 0, marks capped), and lowers `total` by the recorded rise (never below the slots), which is v1's `removeVitality`. |

**Decisions.** Edit-mode removal is a plain sheet save: the host adds no check on the save path (no work before a roll), and trusts the
player's reversal (the game is played among friends). v1's own Vitality save checks (`SpecialCardActions.preserveSave`) keep serving the
v1 effect.

**Conversions.**

- `massDisguise`: a one-Stress `spend` (v1's host marks exactly one Stress, so a declared cost must be absent or one Stress), `startCountdown
  "Mass Disguise — {actor}"` at 8 and v1's guidance line as a report.
- `nightTerror`: `requestAmount` (0 to `gm.fear`, button "Steal Fear and roll"), `changeFear clear`, then with Fear stolen a host-posted
  (`host: true`) physical damage `requestChatRoll` "Night Terror damage" of that many d6 whose consequence carries v1's two lines
  (`values` for the stolen amount, `{fear}` for the remaining Fear), else v1's two lines as reports. One request, as v1's: the host
  checks the stolen Fear against its live pool, discards it, pays the use and posts the roll together. `presentation.explicitReport` now also means that a run without a cost line or report step of its own posts no report
  (its chat roll is the record): `actionReport` returns no lines and the sheet action sends no report (`silentRun`, v2-sheet.ts).
- Fields v1's host ignores beside a kind (steps, report, action `uses`/`usesSource`, other action fields, a Night Terror cost) reject.
- `convertV1VitalityEffect` turns the stored v1 Vitality effect into the permanent instance (`manualChanges` → `permanentGrants[].slots`,
  `vitalityTotalChanges` → `.total`, its threshold modifier a passive `modify`); an authored effect carrying `vitality` or
  `vitalityTotalChanges` is rejected (v1's host refuses a save that adds it). The instance keeps v1's `vitality: true` marker and the
  sheet keeps `vitalityBenefits`, so `migrateVitality` (browser `normalizeSheet` and engine sync, host `SpecialCardActions`) recognizes
  it and creates no second effect. `removePermanentEffect` of a marked effect sets v1's removal markers (`vitalityEffectRemoved`,
  `vitalityRemoval {effectId, editMode}`), and the host's v1 Vitality save check (`preserveSave`) reads the instance's `permanentGrants`
  as the reversal it expects. The converter is not called by any live path yet: saved-sheet hydration (task Q, Q2/Q3) should run it on
  a stored v1 Vitality effect.

**Vitality (task J4).** `specialAction: "vitality"` (the Vitality card) converts with card vaulting (see [Card vaulting (J4)](#card-vaulting-j4)):
`require` the saved `state.vitalityBenefits` is empty and the character holds no effect "Vitality" ("Vitality has already been used permanently."; the
state is the reserved legacy slot of the sheet's `vitalityBenefits`, so a v1-used card stays used), `choose` exactly two of `hp`/`stress`/`thresholds`
("Choose exactly two distinct benefits."), one `branch` per
combination that applies the permanent effect "Vitality" (the +2 thresholds a passive `modify` of that effect, its text v1's "Permanent benefits: ...")
and a recorded permanent `grant` of one slot per chosen track, then `moveCard {operation: "vault", permanent: true}`. The converted card runs only on a
domain card and takes no declared cost (v1 pays only the source's uses).

**Differences from v1.** Mass Disguise reports "spent 1 Stress", "started the countdown Mass Disguise — <name> (8)" and the guidance line
instead of v1's one combined line. Night Terror's amount dialog shows a prompt instead of v1's guidance paragraph and does not poll the
live Fear pool (the host checks the live pool, as v1's); with no Fear stolen its "remaining" line shows the Fear the sheet read. The v1 special card paths (host
`SpecialCardActions`, browser `special-card-view.ts`) were retired with the v1 interpreter in task M.

### Chat claims (G3b2)

**Data.** A rule's `invite: {rules, allowSourceOwner?, maxClaims?, excludeSourceActor?}` names claim rules of the same source
(`rules`: up to 20 IDs, may be empty) that other characters claim from the rule's chat report. Only an action or after-roll rule
with a report may invite (validation code `context`; `reference` for an unknown rule or one that is not a claim). A claim rule has
`trigger: {type: "claim", exclusive?, sourceOnly?, invitedBy?}` and a label. `exclusive`: the first claim of the report closes every
other one (v1 `exclusiveClaim`); `sourceOnly`: only the character whose rule posted the report may claim it, and the report then
offers it to that character (v1 `sourceOnly`); `invitedBy` (an exact source tag such as `feat:Rally`) offers the rule on the
reports of that source of the same character (v1 `Automation.actionBenefits`). A claim rule runs for the claimant: it may use only
`spend`, `change`, `applyEffect`, `removeEffect`, `report`, `roll`, `let`, `branch`, `forEach`, `call`, `require`,
`requestAmount` and `choose`, its `spend`/`change` steps change core tracks only, and no step names a `target` except a `change`
of the inviting character (G3c, below) (code `context`, checked again by the runtime). So a claim never writes the source's
counters, state, pools or the posted roll.

**Invitation.** The sheet adds `invite: {rule, source}` to the inviting run's report (`V2Report`, the batch's `reports[]`): the rule
that invites and the run's source instance key. The host resolves it against that run through the source's v2 automation (P4) and
rejects a report whose run rule declares no invitation (400). It attaches v1's `actionBenefits` wire shape to that report's chat
message with v1's eligibility (`attachActionBenefits`): `options: [{id, label, texts?, exclusiveClaim?, sourceOnly?, steps: [],
source, rule}]` (the option ID is the claim rule ID), `allowSourceOwner`, `maxClaims`, `excludeSourceActor`, `actorIds`,
`claimedBy: []`, `sessionId`, plus `sources: {<source key>: {name, kind, category, automation: {rules}}}` with the offered claim
rules, which the claimant's sheet runs. Instance keys are per sheet, so the host keys a report's source (and the options'
`source`) as `claim:<inviting character ID>:<instance key>`: two characters' sources never share a key, an effect a claim applies
carries that key as its `sourceKey` (so `replaceSource` stacking is per inviting character, as v1's claim stacking filters by the
caster), and the claimed source never shadows a source of the claimant's own sheet. The invitation names its source as the sheet
was before the batch, since a consumable's last use removes its row in the same batch (G3d). It then offers the claim rules other class features of the character invite by the
inviting source's tag. v1's host path offers a v2 feature's `invitedBy` claim rules on v1 action reports too (`actionBenefits`,
read through `SourceAutomation`), so a v2 Maestro works with a v1 Rally. A report with an invitation is committed even without
operations (`needsCommit`, `commitBatch`).

**Claim.** A v2 option's button runs `bus.v2Claim(message, option)` on the claimant's sheet (`v2Claim` in `v2-sheet.ts`): it
validates the report's source automation, runs the claim rule with the claimant as actor (the foreign source is an inactive source
of the run; its blocker disables the button like v1's `actionBlocker`), titles the report with the rule's label (or
`texts.reportTitle`) and commits with `claim: {message: {id, ts}, benefit}`. The batch's `source` and `rule` are the option's, its
one declared source is the inviting character's with `expected: null`, and it has no `runs` or `roll`. The host checks, in v1's
order and with v1's messages (409): the report is from this session and offers benefits, the claimant is eligible, its player has
not claimed one, `maxClaims`, `excludeSourceActor`, the option, `sourceOnly`, an exclusive claim; then that the option is a v2
claim rule the batch runs, read (validated) from the claim rules the host stored with the report, whose kind and name the batch
must declare. As v1 carries a benefit's steps in its report, the inviting character's current sheet is not read: a used-up
consumable, or a card or item dropped since, still has its claims honoured. The claim's operations may change only the
claimant's own tracks and effects, and may mark or gain the inviting character's core tracks (G3c; 403 otherwise); an applied effect names the inviting character as `sourceActorId` and the
source's key and name. A claim that leaves the claimant's sheet unchanged is refused as v1 refuses it ("No benefit available").
`claimedBy` is written to the report in the same store transaction as the sheets and broadcast as a chat (or roll) update. v1's
claim request refuses a v2 option.

**Conversion.** Each v1 `ChatBenefit` becomes a claim rule `<inviting rule>-claim-<id>` (`claim-<source tag>-<id>` for
`actionBenefits`): `cost` becomes `spend` steps of core tracks, `steps` convert with host effect stacking (`replaceSource` unless
`unique`), `report.text` a final `report` step, `texts` the rule's texts. The action or roll trigger with `chatBenefits` gets
`invite`, with `allowSourceOwner`, `chatBenefitLimit` (`maxClaims`) and `excludeSourceActor`. The benefits of an action roll invite
from the run's report, which follows the roll (v1 shows them on the roll's own card). A paid claim whose benefit clears HP
(Bloodbath) clears it first (`change ... as: claimedHp`) and then `require`s that something was cleared, with v1's message "There
is no recoverable HP to clear. No Stress was marked.", before the spends, so v1's refusal before paying holds; it is rejected when
the clear is not the benefit's first step, its amount is not a fixed number, or the cost is HP. Rejected: a rule without a report,
custom resources and `actionBenefits` outside class features (an effect both a claim rule and another rule of the source apply converts since G3x).
`transferStress` converts as below (G3c); `featureAction` converts as `trigger.opens` (G3x, below).

**Changing the inviting character (G3c).** A claim rule's `change` step may carry `target: {expr: "event.claim.source"}` when it
`mark`s `hp`, `stress` or `armor`, or `gain`s `hope` (a cost or a reward of the inviting character, never a clear, a set, scars,
gold or a source resource; code `context` otherwise, in the TS and Java validators and the shared conformance fixtures).
`event.claim.source` exists only in a claim rule and is the actor handle of the character that posted the report. The host
attaches `sourceActor: {id, name, tracks: {hp, stress, armor, hope}}` to the report's `actionBenefits` (the character's core tracks as
the report was posted, from the sheet after the batch), and the claimant's sheet (`v2Claim`) stages the inviting character from
it (every other stat of that snapshot reads 0), so no host round trip is needed to claim. In the batch the inviting character's
operations carry the staged `before`/`after`, but the host applies them to the character's live sheet (the report's snapshot goes
stale as the character plays): `before` is not compared and `after` is recomputed; Hope is capped by its track as v1's `gainTrack`;
a mark that does not fit the free slots is refused (409), not capped, because the claimant has paid for all of it (v1 answers 400).
Only the character whose report it is can be named (`Claim.sourceActorId`), other characters' tracks stay 403.
`transferStress` (Share the Burden) becomes `require` (some marked Stress and a free slot, "There is no Stress to transfer."),
`requestAmount` (1 to the smaller of the claimant's marked Stress and the inviting character's free slots), `change clear` Stress
for the claimant, `change mark` Stress and `change gain` Hope (`as: hope`) for the inviting character, and a `report` of v1's line
("Transferred N Stress from A to B; B gained H Hope."). v1 ignores a transferStress benefit's `steps`, so they are rejected.
`transferHope` and `distributeHope` stay unconverted (blocked on K: choosing allies and staging their Hope needs host-linked
party data; an action has no report to carry a snapshot as an invitation does; K2 specifies that interface under
[Linked grants and source ends (K2)](#linked-grants-and-source-ends-k2)). Task K7 converts both: see [Host-linked actors (K7)](#host-linked-actors-k7).

**Differences from v1.** The claim's chat report and its lines follow the v2 runtime's wording; a claimed effect's `source` is the
source's name, not the benefit's label, and its `sourceKey` is `claim:<caster>:<key>` (v1 stored ""); the host refuses a claim
with 409 where v1 answered 400; an action roll's benefits are offered on the report that follows the roll, not on the roll's card. As v1, an inviting report without
other lines says "Used <label>." The sheet and the host check the same limits; the host is authoritative. Share the Burden: the claim
button is disabled (with "There is no Stress to transfer.") when v1's dialog would offer nothing, the amount prompt is the generic
one, the Hope the report states comes from the report's snapshot (v1 reads the caster's sheet at the claim), and a mark that no
longer fits is refused with 409 and a v2 message.

**Wire and compatibility.** Additive: `invite` is a new optional report field and `claim` a new optional batch field (an older host
rejects both with its error), `sources`, `source` and `rule` are new optional fields of `actionBenefits` (an older client shows a
v2 option's button, whose v1 claim the host refuses). `OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION` are unchanged.

### Effect groups and element choice (I3)

Task I3 owns the Druid rows (`ActionDef.channel`, `aura`, `Automation.channelBenefit`, `EffectDef.earthAuraGrant`), the Sorcerer
rows `ActionDef.channelRawPower` and `Automation.elementChoice`, Warlock `ActionDef.menacingReach`, and `EffectDef.group` and
`features` (handed over by I1). Converted: `EffectDef.group` and `Automation.elementChoice` (floor 766: the Elementalist entry).

**`Effect.group` (v1 `EffectDef.group`).** An effect may name a group (an ID). Applying it first removes every other effect of that
group the holder carries, v1 or v2, whatever its key or source, except DM-managed ones; then its `stacking` applies. This is v1's
`addEffect` (`c.effects.filter(e => e.dmManaged || e.group !== def.group)`, then the effect of the same name). The runtime reads
the group from the actor snapshot (`ActorSnapshot.effects[].group`, `sheetActor` in dispatch.ts) and emits each removal as a
`removeEffect` operation (`reason: "replaced"`) before the `applyEffect`. The host stores the group on the instance (it is part of
the definition, `AutomationBatch.validateEffect`, an ID) and refuses an `applyEffect` while a non-DM-managed member of its group is
still held (409, stale), as for `replaceKey`; a host watch rule's `applyEffect` removes the group first (`EffectLifecycle.removeGroup`).
v1's `addEffect` also replaces a stored v2 instance of its group, since the instance carries `group`. v1's host applies an effect step
of a host-run action without its group, so the converter rejects a grouped effect there (`v1-host-stacking`). Parity: the shared
fixture `effect-group-parity.json` (`i3-effect-group-element.test.ts` against v1's engine, `EffectGroupParityTest` on the host).

**Element choice (v1 `Automation.elementChoice`).** v1 asks for the element at creation (`creationProblems`, `buildCharacter`, the
Mancer's "Choose your element" step; it saves the sheet's `element`) and lets a sheet without a choice set it once on the feature
(a select, then the line "Element: X"). It converts (class and subclass features only; each element an ID, no duplicates, at least
one) to a passive rule `element-choice` declaring the optional enum state `element`, and the state field
`{state: "element", label: "Element", once: true}`. The state is the reserved legacy slot of the sheet's `element` (task B), so a
saved choice seeds it. The creation wizard and its validation read the choices through `elementChoices` (rules.ts): v1
`elementChoice`, or the enum of a v2 source's passive state `element`. The host reads the state as an optional enum
(`PassiveStatFold`) and accepts a state write of one of the values (`ElementChoiceStateTest`). Difference from v1: the field follows
the source's actions on its row (v1 placed the select before them); a choice made on the sheet is saved in the source's state, not
in the sheet's `element` field.

**Not converted (named blockers).**
- `ActionDef.channel`, `Automation.channelBenefit` and `ActionDef.aura`: converted by task I7 (see
  [Effect tags and weapon expressions (I7)](#effect-tags-and-weapon-expressions-i7)).
- `EffectDef.earthAuraGrant`: never authored; the host grants every saved player-owned sheet an Earth aura option while a druid holds
  both Earth effects (`DruidEffects.synchronizeEarth`). A cross-actor grant following another actor's effects is K2's linked-grant
  handler (owner K).
- `ActionDef.channelRawPower`: converted by task J4 (see [Card vaulting (J4)](#card-vaulting-j4)).
- `ActionDef.menacingReach`: converted by task I7 (below).
- `EffectDef.features`: converted by task J1 with the transformation forms (see [Transformations (J1)](#transformations-j1)).

### Multi-target dice (H1)

Task H1 migrates Deathrun (the backlog's "multi-target dice" handler) with **primitives, not a registered handler**:
one damage roll is dealt to successive targets, losing a die each time, so the reusable part is "post a roll in chat
again without some of its dice". No code is selected by a feature name, the handler registry stays empty, and another
feature reuses it with its own JSON (a different `count`, dice filter, label or consequence; the reuse fixture is
"Chain Lightning" in `h1-multi-target-dice.test.ts` and `OnlineSessionServerTest`).

**`repostRoll {where, count, prompt, label?, consequence?, unavailable?, as?}`.** Only in an after-roll rule's own steps
(validation code `context` before a roll, in an action or other rule, and in a template called after a roll; the
runtime also fails it in a template). The run evaluates `where` for each `event.roll.dice` entry (`die` in scope); a
selected die must count toward the total (a kept die, not a Combo Strike or subtracted die, else the run fails with
code `dice`), and a roll with Duality dice fails (`unsupported`, a copy would carry a second Hope reward). With
`count` or fewer selected dice it fails with code `unavailable` and `unavailable` (`{source}` is the source's name;
default "<source>: no dice are left to remove"). Otherwise it asks the `choose` interaction (options `Die <n>: <face>`,
IDs the dice's indexes, exactly `count`), emits `{type: "repostRoll", source, from: "event-roll", dice, label?,
consequence?}` and binds, as `as`, the number of selected dice that remain (no face is rolled, so the run knows it).
The sheet's pre-click probe stops at the step (`STOPS`), like other interactive steps.

The batch maps `dice` to positions among the message's faces as for `editDice` (`buildBatch`), and the run names its
roll as every after-roll run does. The host (`AutomationBatch.repostRoll`, `RepostedRolls.repost`) authorizes it like a
posted-roll change: an after-roll rule of the run's source with a `repostRoll` step whose `count` equals the number of
dice and whose literal `label` and `consequence` equal the operation's (403 otherwise), within the step's allowance. It
builds the new roll from its stored copy of the roll in chat: each removed die must count toward its breakdown entry's
total; an entry that loses a die keeps only its remaining kept dice, as plain dice per term (`4d8kh3` without one kept die
is `2d8`), and its constants, as v1's Deathrun rebuilt its weapon pool; other entries are unchanged; the entry and roll
totals lose the removed faces (twice in a `(...)*2`
entry, and a feature's dice-less doubling entry shrinks with them, as `PostedRollEdits.doubleIntoDoublingEntry`); the
message expression follows the entry. An entry that would lose every die, a Help Ally pool, a Combo Strike entry, a
Duality roll or a stale index is refused (400). The copy keeps the roll's tags, weapon, identity, recipient, actor and
contributions' `option` tags, gets a new id and time, drops claims, reward, outcome and `ref`, takes `label` if given
and shows `consequence` (with `{result}` as the new total) as its `featureRoll` under the source's name. The server posts
it after the batch's messages in the same store transaction (with the original roll's claim) and delivers it to the
roll's recipients. Nothing waits on the host before a visible roll: the batch is the request that makes the new roll
visible, after the player chose the die. Client-trusted like every roll operation: the host does not re-evaluate `where`.
Additive wire change (a new operation type an older host rejects), so `OnlineProtocol.VERSION` and
`RemoteCompatibility.VERSION` are unchanged.

**Marking the run's dice: option tags on weapon damage (task H1 extension of G2e).** On a weapon damage roll, the tag of a
selected v2 option whose source reads it (`optionTag`) is added to the roll's tags, and an option with
`outgoingDamage.proficiency` also puts it on the weapon dice contribution (the first one, which its Proficiency scales,
unless it is tagged already), so `event.roll.dice[].option` marks those dice. Every other damage roll keeps v1's tags.
A die a feature maximizes in that tagged contribution (Versatile Fighter, `maximizeDie`) is a constant of its expression;
the contribution lists its sides in `maximized` (`RollContribution.maximized`), the host keeps the list on the breakdown
entry (`tagOptionDetails`), and `event.roll.dice` lists each as a kept die at its maximum with pool `maximized`, addressed
after the message's faces (`PostedRollRef.dice`). `repostRoll` can remove it (the host drops one constant of those sides),
as v1's Deathrun inserted the maximized die into its run; `editDice` refuses it (code `dice`), having no face to edit.
A half-Proficiency damage roll (Glancing Blow) refuses an option with a tag or `minimumProficiency` (dialog blocker), as
v1's host refused the Deathrun option there: the half-Proficiency host path replaces the roll's tags and checks only the
options' own Proficiency.

**v1 Deathrun conversion (`deathrunRun` in convert-v1.ts).** An effect with `deathrun: true` must have a `counter` and
exactly one roll option with `deathrun: true` (`roll: "damage"`, `weapon: "any"`; only `id`, `label`, `texts`,
`description`, `defaultOn` and `hostOwned` beside it). The effect gets, beside its other rules:

- `option-<id>`: the option, before a damage roll, while `state.counter == 0` and the roll is a weapon roll that is not
  a spell's: `rollModifier 0`, `outgoingDamage {proficiency: 1, minimumProficiency: 0}` (v1 `deathrunProficiency(c, 0)`
  is the unfloored Proficiency plus one) and `setState counter + 1`.
- `option-<id>-continue` ("Continue <name>", section `feature`, `noReport`): on a damage roll carrying the option's tag,
  `repostRoll` of one die where `die.kept && die.option == optionTag(id)`, `setState counter + 1`, and `removeEffect` of
  the run when one weapon die is left.
- `option-<id>-exhausted` (automatic, `repeatable`, `noReport`): on the run's first roll, `removeEffect` when it keeps at
  most one weapon die.
- `trigger-<id>` for each `deathrunResult` trigger of the source whose `endEffect` names the effect (moved into the
  effect, as F3 moves `advanceEffect` triggers): "End <name>" on a roll with the tag. A `deathrunResult` without such an
  effect is rejected (`v1-reference`), and `deathrunRoll`/`deathrunRemaining` (v1 host-written pool of a run in progress)
  are rejected in a definition (`v1-unsupported`).

v1 Deathrun sources (homebrew v1 catalogs, stored v1 copies, Copycat borrows, and effects active when a sheet updates)
keep running on the v1 browser and host paths (`BoneValorRules`, the `deathrun` branches of the host-owned card roll and
the save guard, the dialog die selector, the chat "Continue Deathrun", `deathrunProficiency`), which read only v1 fields
and never ran for a v2 source, were retired with the rest of v1 in task M.

**Differences from v1.** The continuation is a chat button on the latest result with a die choice, instead of reopening
the weapon damage dialog with a die selector (that dialog no longer offers the run once it has rolled; the choice has no
preselected lowest die). Each continuation copies the latest result rather than the first roll, which gives the same dice
and totals (randomized v1 parity in `RepostedRollsTest`). The run ends with the roll that leaves one weapon die, not when
the next weapon damage dialog opens. The effect shows no "Deathrun: N damage uses / M dice remain" badge (its counter is
state). A continued roll keeps a maximized die as the constant `+<sides>` (with `maximized`) rather than as a face, with
the same total and run length as v1.

**Pilot pattern for later handler tasks (J, K, L).** A behavior that needs host-built results after a roll is a step,
not a handler: declare the step in `schema.ts` and the JSON Schema, validate its context in `validate.ts` and
`AutomationValidator` (with shared cases in `validation-conformance.json`), emit a closed operation from the runtime
with client-chosen indexes only, map indexes in `buildBatch`, authorize it in `AutomationBatch.authorizingStep` by a
step of the run's own rule with equal literals, build the result on the host from its own stored data, and post it in the
batch's store transaction. A step that needs a choice asks an existing interaction (`choose`) with options it computes.
A registered handler (`options.handlers`) stays the last resort: it would also need registration in both live loaders,
both validators' signatures and a host executor, none of which exist yet.

### Effect tags and weapon expressions (I7)

Task I7 adds `Effect.tags` with the expression `hasEffectTag(tag)`, the expressions `weaponName(slot)`/`weaponRange(slot)` and
`{param}` placeholders in effect text, and converts `ActionDef.channel`, `Automation.channelBenefit`, `ActionDef.aura` and
`ActionDef.menacingReach`. Floor 770 (769 before I7): the Pact of the Wrathful specialization (Menacing Reach, Diminish My Foes) is rewritten; the
Warden of the Elements entries stay held by `grantsFeatures` (K4, converted since) and the Earth Dominion mitigation (L); the aura features themselves
convert since the catalog names their element (below).

**`Effect.tags`.** An effect may carry 1-16 distinct tags, each an ID or two IDs joined by `:` (`channel:Fire`; JSON Schema
`effectTag`). The runtime keeps them on the holder's effect (the snapshot's `effects[].tags`, so an effect applied earlier in the run
counts), the G1 batch stores them on the instance (`AutomationBatch.validateEffect`, 400 for a malformed or duplicate tag) and a host
watch rule's `applyEffect` copies them. `hasEffectTag(tag)` (boolean; a string argument) is true while the actor holds an effect
carrying the tag, DM-managed ones included: the runtime answers it from the staged actor effects, `dispatch.ts`'s queries and the
host's `SheetQueries.hasEffectTag` from the sheet, all through one derivation (`effectTags` in evaluate.ts,
`SheetQueries.effectTags`; the actor snapshot carries each held instance's derived tags, so a run reads them as the committed sheet
does, and an untagged v2 channel effect carries none in either). A v2
instance (it has a `key`) carries its stored `tags` only. A v1 instance has none except a channel effect: v1 (druid.ts) finds the live
channel as the effect of group `channel` and reads its element from its name (`name.replace('Channeling: ', '')`, `activateAura`), so a
v1 effect of group `channel` carries `channel` and `channel:<element>` read the same way (a v1-compatibility path only). That keeps v1 channel effects of live games working with v2 benefits and
auras. It is in the host evaluation subset; shared cases in `evaluation-conformance.json` (the `druid` sheet) and
`validation-conformance.json`.

**`weaponName(slot)`, `weaponRange(slot)`.** The name and saved range text (not normalized) of the active weapon in the slot, found as
`weaponDie` finds it (an effect's replacement weapon counts), as `optional string`, absent while the slot is empty. The slot is a
literal `"primary"` or `"secondary"`. Host evaluation subset (`SheetQueries.weaponName`/`weaponRange`; a non-string name or range is
a `value` error there).

**`{param}` effect text.** When an effect has `bindings`, `{name}` placeholders in its `text` name bindings (validator code `text`,
"Missing effect binding", for an unknown one; a substituted binding must be a number, string or boolean, code `type`) and the runtime
fills them as the effect is applied (`formatText`; `{{` and `}}` are literal braces), so the holder stores the filled text and the
binding values stay in `params`. Without `bindings` the text is literal, as before. The converter doubles the braces of a v1 text
when the effect gets bindings (`die` effects).

**Channel (v1 `ActionDef.channel`).** The channel action's steps must apply an effect of group `channel` (v1 fails "Channeling
configuration is missing its effect." after paying otherwise: rejected, `v1-ambiguous`); that effect carries the tags `channel` and
`channel:<element>`. View.ts reaches the channel and aura paths only after its other action paths, so those fields (`selectAmount`,
`hostOwned`, `target`, `check`, `chatBenefits`, `actionRoll`, `damage`, `table`, the Warlock fields...) are rejected beside them, as is
`aura` beside `channel`. v1 then applies the `channelBenefit` of every active feature of that element; in v2 each benefit is a rule of
its own source (below). For a sheet whose benefits stay v1 (Dominion v1, channel v2), the host links them:
`DruidEffects.linkLegacyChannelBenefits`, called first in `HostEffectLifecycle.afterChange` (every saved change and G1 batch), finds
each effect with stored `channel:<element>` tags that the previous sheet did not hold (by ID) and adds the `channelBenefit.effect` of
every v1 feature of that element (the sheet's features and effect-granted features, not of a disabled actor) with `requiresEffect` set
to the channel effect's name, through v1's `addEffect` rules (the group's other effects and the first same-named effect go, DM-managed
ones stay; `until` defaults to `manual`, `modifiers` to `[]`, `source` the feature name). A v1 channel effect is linked by v1's own
browser path; a v1 channel beside v2 benefits enters their watch rules through its derived tags.

**Channel benefits (v1 `Automation.channelBenefit {element, effect}`).** Class, heritage and transformation features only (else
`v1-ambiguous`). A benefit of element `<E>` becomes the host-applied watch rule `channel-benefit` (G3h) entering on
`hasEffectTag("channel:<E>")` whose `applyEffect` applies the effect (v1's `addEffect`: `replaceKey`) with `while:
hasEffectTag("channel:<E>")` joined to its own `while`; v1 overrides the benefit's own `requiresEffect` with the live channel's name,
so that field is dropped. A benefit effect with bindings (a v1 `die`) is rejected (`v1-benefit-bindings`): its watch rule would be
browser-run, not host-applied; no catalog benefit has one. An aura benefit (`element: "aura"`) becomes `aura-benefit`, entering on `hasEffectTag("aura") &&
hasEffectTag("channel:<A>")` and applying its effect in group `aura` (v1 forces the group) with `while: hasEffectTag("channel:<A>")`.
v1 names the aura's element only in the feature name ("Elemental Aura: <A>", read by `activateAura`), so an aura benefit needs
`channelBenefit.auraElement: "<A>"` (code `v1-aura-element` without it, owned by task I in the coverage report).

**Aura (v1 `ActionDef.aura`).** A row blocker `hasEffectTag("channel")` ("Channel an element first", v1's `actionBlocker`), the
action's use and steps, then the aura request: an effect named after the action label (key and name), group `aura`, tag `aura`,
duration `manual`, `while: hasEffectTag("channel")`. The aura feature of the channeled element enters on the request in the same host
transaction and applies its aura in group `aura`, which removes the request (group replacement), so the holder ends with v1's effects
(the channel and "Elemental Aura: <A>"). Its aura has no `aura` tag, so a later channel switch does not re-enter: the Fire aura ends
with the Fire channel (`while`), as v1's `requiresEffect` ends it.

**Menacing Reach (v1 `ActionDef.menacingReach`, host `resolveWarlockAction`).** Host-run in v1 (stacking `replaceSource`). Row
blockers in v1's order: `present(weaponName("primary"))` ("Equip a primary weapon first"), a known range ("The primary weapon has no
supported range.": `Melee`, `Very Close`, `Close`, `Far`, `Very Far`, case-insensitive) and `!hasEffect("Menacing Reach")` ("Menacing
Reach is already active"). After the cost and uses the action applies the manual effect "Menacing Reach" whose text is
`{weapon} reach: {range} (normally {normal}). Ends after a successful attack with this weapon.` with the bindings
`coalesce(weaponName("primary"), "")`, the next range (Very Far at most) and `coalesce(weaponRange("primary"), "")`, and reports the
same line (`explicitReport`: "spent 1 Favor" and the line). Only a cost of exactly 1 Favor converts (v1 reports "Spent 1 Favor."
whatever the cost); `steps`, `report`, `endEffect`, `toggleEffect`, `costConditions` and the other action paths are rejected beside it.

**Parity.** `i7-tags-weapons.test.ts` compares the v2 runtime with v1's druid.ts and `actionBlocker` and pins
`i7-parity.json` (converter output and v1's real results). `I7HostTest` runs the host watch rules, the lifecycle, the batch and
`linkLegacyChannelBenefits` on it; `OnlineSessionServerTest.menacingReachV1HostMatchesTheI7Fixture` runs v1's real host on its
Menacing Reach cases (the effect text, or the refusal). No rule runs before a visible roll: watch rules run on saved changes only.

**Differences from v1.**
- A benefit or aura watch rule reacts to the transition: a Dominion feature gained while channeling applies its benefit at once (v1
  waited for the next channel); an effect removed by hand while channeling stays removed until the next channel, as in v1.
- The benefits are applied by the host in the action's batch (and by the host on the next saved change for a v1 channel), not by
  the browser; an offline sheet without a host applies none. The aura's source is the aura feature (v1: "Elemental Aura").
- Aura: the report has no "Gained Elemental Aura: <A>." line (the aura is applied by the host after the run); without an aura
  feature of the channeled element the request stays (until the channel ends) where v1 refused before using the aura.
- Menacing Reach: the unknown-range refusal is a row blocker (v1's sheet sent the action and its host refused); the blockers' wording
  is the sheet's (no trailing period on two of them); the effect's `source` is the feature name (v1: "Menacing Reach").

**Catalog data change (approved by the user, task I7).** In `dmmap-daggerheart/classes.json`, entry
`druid-warden-of-the-elements-specialization`, each aura feature's `channelBenefit` names its element beside `"element": "aura"`:
"Elemental Aura: Fire" `"auraElement": "Fire"`, "Elemental Aura: Earth" `"auraElement": "Earth"`, "Elemental Aura: Water"
`"auraElement": "Water"`, "Elemental Aura: Air" `"auraElement": "Air"`. v1 ignores the field (engine.ts's `Automation.channelBenefit`
declares it optional; `i7-tags-weapons.test.ts` shows `activateAura` unchanged). The four features convert; the entry stays held by K4.

### Entities (J0)

Task J0 defines the generic v2 entity interface that the J subtasks (beastform J1, companion J2, Copycat J3, card vaulting J4,
mutagens J5) build on, and migrates v1's Summoner entities (`Automation.entity`, `ActionDef.summon`) with **primitives, not a
registered handler**. Floor 779 (775 before J0): the four Summoner subclass entries that only these fields held now convert,
though the catalog keeps them v1 for now (see "v1 conversion" below). There are two kinds of entity, and a source may use either:

- **Counted entities** live in a resource pool: the pool's value is how many the character holds. Every reader of the pool
  (costs, `requiresResource`/`resources.<id>` conditions, `@<pool>` values, group limits) keeps its meaning. v1's Summoner circles
  are counted entities: the circles stay the character pools N2 made of them, and no legacy shape fills `entities`.
- **Individual entities** are records in the source's saved `entities` (`createEntity`, `selectEntities`, `updateEntity`,
  `removeEntity`, see [Persisted automation state](#persisted-automation-state)), each with an ID, kind, name and declared
  stats. Use them when each entity has its own stats (a companion, a summoned creature with HP).

**`entityPool {resource, name}`** declares that this source's entities named `name` (1-240 characters) are counted in its local
resource `resource`: a resource it declares, or a pool it binds with `access: "write"` (validation code `reference`; a source
counts each resource once, code `duplicate`). A declaration: directly in an unconditional passive rule (code `context`, message
`entityPool must be directly in an unconditional passive rule`).

**`summonEntities {count, unavailable?}`** (action rules only, code `context`) adds counted entities to the entity pools of all
active sources, as v1's summon did:

1. The pools are the active sources' `entityPool` declarations (`summonPools`): the first source that counts entities in a
   pool names them and owns its reaction; a pool no active source defines is skipped; pools follow v1's resource order. Each
   pool shows its resource's label, the entities it holds and how many more its own maximum leaves room for (`space`). The
   group limit is that of the first pool whose resource declares `group` and `groupMax` (v1 `summonLimits`): `total` is the
   group maximum, `held` what every member of the group holds (absent counts 0) and `room` the difference.
2. With the group full or no pool with space, the run fails with `unavailable` (default `Your Entity limit is reached`, `{source}`
   is the source's name). The sheet reports it as the row's blocker after the leading `require` steps and before an exhausted
   use or an unpayable cost (`summonUnavailable`), the order of v1's `actionBlocker`.
3. It asks the `summonEntities` interaction (`SummonRequest {prompt (the rule label), pools, perAction, total, held, room}`,
   `null` for no group) for a whole number per pool ID, at most `floor(count)` in all. The answer is checked with v1's messages
   (`summonProblem`: `<label> can hold N more <name>s.`, `One summon adds at most N Entities.`, `You can hold N Entities in
   total; M more fit.`, `Enter whole numbers of Entities.`, `Choose at least one Entity to summon.`); a breach fails the run
   (code `interaction`). The sheet's dialog is v1's summon dialog (`summonDialog`): title and heading the action label,
   "Summoning S of up to P this action; holding H of T in total.", one "<name> - <label> (N held)" number row per pool, the live
   problem and Cancel/Summon.
4. For each pool with a count, in pool order, the pool's own source gains its resource by the count (a `change gain`), the run
   emits the report-only operation `{type: "summonEntities", source, name, label, count}` (folded, never sent to the host),
   and every `entities.summoned` rule of that source whose condition holds runs with `event.entities {resource, count}` (the
   local resource ID and the count). v1 ran an entity's `steps` once per circle a summon added to.

**Run parts.** The pool changes and reactions run *as the pool's source*, so a summon can touch pools only those sources may
write (Divine Manifestation's extra Hope dice). The runtime records the run's parts by source (`RuntimeResult.segments`: each
part's source, operation count and staged state after it), and `commitRuns` turns a completed run into one chained commit run
per part; the first carries the whole run's report. The G1 batch already checks each run's pool and state writes as its own
source's (`AutomationBatch` `runs`), and `buildRequestBatch` puts every run's source in the batch snapshot. Nothing host-bound
comes before a roll: a summon requests no roll, and a rule cannot hold both a summon and a `requestRoll` (validation code
`context`, `summonEntities cannot run in a rule that requests a roll`; the runtime fails either order too), because a requested
roll's paid prefix commits one run.

**Display and reports.** The source row shows each individual entity the source holds as a read-only field beside its modes
(F2): its name and its stats ("hp 3, armor 1"; `SourceView.entities`, `entityField`). Counted entities show as their resource,
as v1 showed the circles. An action report names entity changes: `summoned N <name>s (<label>)` for a summon (v1's line,
instead of the pool change), `added <name> (<stats>)` for `createEntity`, `updated <name>: <stats after>` for `updateEntity` and
`removed <name>` for `removeEntity` (the name as the run left the entity, else as it was before). A mode change keeps F2's
`entered`/`left` lines.

**v1 conversion.** `Automation.entity {resource, name, steps?}` becomes a write `bindPool` of the circle (unless the source
declares it), `entityPool {resource, name}` (rule `entity`) and, for non-empty `steps`, the rule `entity-summoned` (event
`entities.summoned`) with the converted steps. `ActionDef.summon {count}` becomes a `summonEntities` step after the action's
cost, uses, steps and report (v1 runs the action, then adds the Entities); only the common action fields may sit beside it
(v1's sheet handles summon before `confirm`, rolls and every later field, and the help, Splendor, amount, host, special,
Copycat and Witch fields instead of it), else `v1-ambiguous`. v1 never summons from a roll option or trigger (there `summon`
only blocks the row), so it rejects there. The Summoner subclass entries convert but stay v1 in the maintained catalogs
(`HELD_BACK` in `rewrite-catalogs.ts`): they bind the circle pools, which only the `summoner` class entry shares, and that entry
stays v1 until its `distributeHope` converts (K); a v2 binder of a pool no v2 source shares cannot spend or gain it (N1). Task K7 converted
it and released them (see [Host-linked actors (K7)](#host-linked-actors-k7)). the v1
Summoner paths (`summonCircles`, `summonEntities`, the view's summon dialog) were retired in task M.

**Differences from v1.** The summon's pool changes and the entity reactions commit as runs of the sources that count the
entities (one atomic batch), where v1 wrote the circles from the summoning action. On a mixed sheet v1's own summon dialog counts
only v1-defined group members (N2's transitional note).

**Pilot pattern for J1-J5.** Model an entity the character holds as a counted pool when only its number matters, otherwise as an
individual entity with declared stats; react to it with rules of the source that owns it (an event rule, as `entities.summoned`),
and let a step that touches several sources' state split its run into parts rather than widening one source's write access.
Reuse fixture: "Beast Caller" in `j0-entities.test.ts` (two local resources in a group, its own names, limit, unavailable text and
a conditional `entities.summoned` rule). Parity: `j0-entities.test.ts` runs v1's `summonCircles`, `summonLimits`, `summonProblem`,
`actionBlocker` and `summonEntities` on the same Summoner sheets; `AutomationBatchJ0Test` replays the pinned batches
(`j0-summon-batches.json`) on the host and checks v1's resulting circles, Stress and extra Hope dice.

### Feature grants and party downtime (K4)

Task K4 converts `Automation.grantsFeatures` and `Automation.groupGrantedFeatures` (floor 849, 846 before K4: the Elemental Aura, Elemental
Incarnation and Troubadour foundation entries) with **no handler and no new rule or step**: both are catalog presentation, so
they become two optional fields of `Automation.presentation` (JSON Schema, both validators through the shared schema, conformance fixtures):

- `presentation.grantsFeatures` (1-64 distinct labels): the other features of the same source that the feature grants. A character
  that holds the feature but not the named one gets a catalog copy on load, and a held copy's text refreshes (`updateCharacterAutomation`,
  counters and usage are kept). Class, subclass and heritage features only (the converter rejects other categories, as v1 reads them there only).
- `presentation.groupGrantedFeatures: true`: nests the unambiguously matched granted features under this feature on the sheet,
  quick access, creation and the compendium. v1's `false` reads as absent.

`feature-groups.ts` (`grantedFeatures`, `groupFeatures`) reads either form (v1 keys on the automation, or the v2 `presentation` of a
block with `rules`), so a converted feature groups and hydrates exactly as before; a stored v1 copy keeps working. The host never
reads either field. Parity: `k4-feature-grants.test.ts` compares v1 and v2 grouping and on-load hydration for every maintained source.

**Party downtime.** `Automation.partyDowntime` and `EffectDef.partyDowntimeGrant` converted after RD1 (see [J5 and party downtime](#j5-and-party-downtime)): the grant is a host-applied `Effect.linked {to: party}` (K2 `LinkedGrants`) whose effect carries the downtime action; `synchronizeDowntime` retires with v1 (M).
The Troubadour songs run on the host as v2 (`OnlineSessionServerTest.v2SongsApplyOwnerBenefitsAndPersistOneClaimPerPlayerLikeV1`, `interruptedV2SongClaimRecoversTheSheetAndMarkerBeforeRetrying`: invitation, one claim per player, Virtuoso's second use, recovery of an interrupted claim); v1's host-run song tests are `V1_ENGINE_TESTS`. The Slayer
mastery entry stays on v1 until the Slayer foundation converts (RD3). Stance Fighter (Brawler foundation) and the Earth Dominion entry (Warden mastery) still carry
stance and channel-benefit `mitigation` (L), so their entries stay v1 though `grantsFeatures` no longer blocks them.

### Card borrowing (J3)

Task J3 converts `ActionDef.copycat` (Copycat) with **one reusable step, not a registered handler** (floor 818, 817 before J3: the Copycat
entry). The step follows the pilot pattern (a host-built result after the run): the browser asks, the run emits a closed operation, the
host builds the copy from its own data in the batch's transaction.

**`borrowCard {prompt, maxLevel, as}`** (a top-level step of an action rule; `maxLevel` 1-12; schema, both validators and the shared
conformance fixtures). It asks the `borrowCard` interaction (`BorrowRequest {prompt, maxLevel}`) before anything is paid, as v1's dialog
opened first. The answer is `BorrowChoice {actor, from, name, level}` (the lending character's ID and name, the card and its printed
level); a card above `maxLevel`, an empty name or lender, or a missing picker fails the run (code `interaction`). It binds
`{name, level, from}` to `as` (type `{object: {name: string, level: number, from: string}}`) and emits `{type: "borrowCard", source,
actor, card, level, maxLevel}`. The source's other steps pay for the card (the cost may read `results.<as>.level`) and report it. The
sheet's picker is Copycat's dialog (`pickCopycatCard`: the host's `GET /api/copycat/<id>` list of the other active characters' catalog
cards of level 1-8, searchable, with each card's Hope cost and the unaffordable ones disabled). That list is fetched when the player
presses the button, not before a roll, so no round trip precedes a visible roll.

**Host.** `AutomationBatch` checks the operation (closed shape; `level` 1 to `maxLevel`; the source is a card of the batch's
snapshot; at most one per batch; never in a claim) and returns it in `Result.borrowings`. `OnlineSessionServer.applyBorrowing` then
applies it to the acting sheet before the batch is saved, in its transaction: the source row must be the acting character's own
Copycat card (by its instance ID); the lender must be another active character who still holds the card in the loadout, and the card
must not be Copycat; the card's catalog level must be the operation's `level` (409 "That card's level changed" otherwise, so the
browser's cost followed from the real level); `installBorrowedCard` (shared with v1's host action) ends the card borrowed before and
stores the copy of the catalog card on the row as `borrowedCard` (`CopycatCards.prepare`) and raises `compendiumRevision`. The
batch's own operations paid the Hope and spent the use. As everywhere (user decision: no anti-cheat), the host trusts the batch's `maxLevel`, Hope spend and use like any other v2 batch: it does not
re-check that they accompany the operation or are right.

**Ending a borrowed card.** v1 ended it (`CopycatCards.clear`, `clearBorrowedCard`) by removing the effects, pools and usage under its
`Copycat/<card>` names, on a rest, when the lender vaults the card, or when it is replaced. A v2 borrowed card also keeps saved state
under its source keys `<row instance ID>/borrowed` and `<row instance ID>/borrowed/spell:<spell>` (`automationState.sources`) and effects
whose `sourceKey` is one of them; both are removed with the card (J3), so the next card never inherits a spent counter. The Copycat's own
use (`card:Copycat`, key `<row instance ID>`) is kept, as before.

**Namespacing a v2 effect group.** `prepare`/`prepareBorrowedCard` rewrite a v2 effect's `group` (an ID) to `Copycat_<card>_<group>`
(characters other than letters, digits, "_" and "-" replaced by "_", at most 128; `CopycatCards.borrowedGroup`, `borrowedGroup` in
copycat.ts) so the copied card still validates; v1 effects keep `Copycat/<card>/<group>`. Every `Effect.group` of the borrowed card is rewritten the same way wherever an Effect appears (an applied effect, a `setMode` effect, a
`linked` grant's effect, an effect's own nested rules), so the groups still match one another. Other "group" fields name something local to
the borrowed source and keep their text: a `setMode`/`clearMode` mode group and its `modes` references (saved under the source's own
`<row id>/borrowed` record), a resource `group` and a roll-claim `group`. No maintained card uses effect groups or modes; the tests use
synthetic cards. Only the effect field changes (a v2 group is not replaced wherever the same text occurs). This fixes the carried I3 note (`CopycatCards.java` prefixed every effect group with "/").

**v1 conversion.** `ActionDef.copycat: true` becomes, in the action's rule: `borrowCard {prompt: "Copycat - choose a domain card",
maxLevel: 8, as: "copied"}`, then `spend hope ceil(results.copied.level / 2)` (v1 `CopycatCards.cost`, whatever cost the action declares), then
the source's once-per-long-rest `use`, then `report "Copied {card} from {from}; ends on any rest or when that actor vaults the original card."`.
v1's host ignores every other field of the action and refuses any source limit but once per long rest (`max` 1, `per` `longRest`), so the
converter rejects other fields and other limits (`v1-ambiguous`). A v1 Copycat (a stored copy, a homebrew catalog) keeps running on
v1's host action (`copycatAction`) and may borrow a v2 card: the copy keeps its v2 rules and its pools need no seeding (the fold reads
an absent `Copycat/<card>/<pool>` as the declared initial value).

**Differences from v1.** The report is the cost line "spent N Hope" and "Copied <card> from <lender>; ends on any rest or when that actor
vaults the original card." under the title "Copycat" (v1 posted one line "Spent N Hope and the once-per-long-rest use. Copied from
<lender>; ..." under "Copycat - <card>"). The Hope is checked when the batch commits, not when the host action runs (the picker already
disables a card the character cannot afford, as before).

**Reuse fixture and parity.** A different source with another name, prompt, maximum and cost ("Mimic": Stress equal to the card's level)
in `j3-card-borrowing.test.ts`. Parity: the browser test runs v1's cost (`copycatCost`), blocker (`actionBlocker`) and
once-per-long-rest limit beside the converted entry and pins the batch it builds in `j3-copycat-batch.json`; the host applies that fixture
(`OnlineSessionServerTest`: `aV2CopycatBorrowsThroughTheBatchLikeV1...`, which also refuses a forged lender, card, level and source, and ends
the card on the lender's vaulting with its v2 state keys) and runs v1's host action borrowing a live v2 Flight through `/api/copycat`
(`aV1CopycatBorrowsALiveV2Card...`, the R3 test). `AutomationBatchBorrowCardTest` and `CopycatCardsTest` cover the operation and the
namespacing and clearing.

### Card vaulting (J4)

Task J4 migrates v1's card vaulting (`ActionDef.vaultSource`, `ActionDef.codexSwap`), Sorcerer Channel Raw Power (`ActionDef.channelRawPower`),
chosen effects (`ActionDef.chooseEffects`, Sorcerer Transcendence) and the Vitality card with **primitives, not a registered handler**: one new step,
`moveCard`, plus the existing `choose`, `branch`, `applyEffect`, `change` and `grant`. Floor 822 (817 before J4): the `sorcerer` class entry (Channel
Raw Power, with Volatile Magic, which `channelRawPower` held), the Elemental Origin mastery entry (Transcendence), Counterspell, Codex-Touched and
Vitality convert and the maintained catalogs are rewritten.

**`moveCard {operation, prompt?, permanent?, as?}`** (a host batch operation `{type: "moveCard", source, operation, card, at, own?, permanent?,
take?, takeAt?}`; not in a passive or claim rule) moves a card of the acting character:

- `vault` without `prompt` moves the source's **own** card from the loadout to the vault: the loadout row holding the source's instance ID (a
  card source's row, or, for a borrowed source or a card's spell, the row it lives on; `own: true`). A source with no loadout row fails the run
  ("This card is no longer in your active loadout.").
- `vault` with `prompt` asks (the `choose` interaction, one option per loadout card, "<name> (level N, <domain>)") for any loadout card and moves it
  ("No cards in your active loadout." when there is none).
- `permanent` (only with `vault`) also marks the vaulted card `permanentlyVaulted`: it cannot return to the loadout. A character with a fixed
  testing loadout (`testingCharacter`) keeps the card in place, marked, as v1's Vitality did.
- `swap` (requires `prompt`, cannot be `permanent`) asks for a vault card that is not `permanentlyVaulted` ("No cards in the vault.") and exchanges
  it with the source's own loadout card in that card's position, without a Recall cost. A fixed testing loadout cannot swap ("The testing loadout
  cannot be changed.").
- `as` binds the card that went to the vault (for a swap, the source's own card), as `{name, level, domain}`. A step cannot read other card fields.

The browser reads the cards through `CharacterQueries.cards(source)` (`dispatch.ts`); a run without it fails with `unavailable`. The operation names
each card by position and name, and the host (`AutomationBatch.applyCardMove`) checks both against the saved loadout and vault (409 "The cards changed
while this workflow was running" or "This card is no longer in your active loadout."), that `own` names the row the source's instance ID names (400),
refuses a swap on a fixed testing loadout or with a permanently vaulted card (409), moves the card and raises `compendiumRevision` (as v1's
`vaultSource` did). A claim batch cannot move cards. Nothing host-bound precedes a roll: a move commits with the run that reads the posted roll.

The report line reads "moved <card> to the vault" ("... permanently"), or "replaced <own> with <card> without Recall cost" (v1's wording).

**v1 conversion.**

- `vaultSource: true` on a roll trigger of a domain card (Counterspell) appends `moveCard {operation: "vault"}` after the trigger's other steps
  (v1's host vaults the card after the feature action's roll; the trigger's own gates, such as `successIfKnown`, decide whether it runs). On an action,
  an option or a source that is not a domain card it is rejected (v1 ignores it there).
- `codexSwap: true` on an action of a domain card appends `moveCard {operation: "swap", prompt: "Choose a card from your vault."}` after the action's
  cost, uses, steps and report. v1 handled it before every other action field, so only the common fields and `confirm` may sit beside it, else
  `v1-ambiguous`. The action's `uses` and `loadoutDomain` gate convert as any action's.
- `channelRawPower {effect}` appends `moveCard {operation: "vault", prompt, as: "card"}`, a `choose` of "hope" or "damage", and a `branch`: Hope
  equal to the card's level (`change gain`, capped by the Hope track) or the effect, applied with the bindings `card`, `level` and `bonus` (twice the
  level), its text replaced by v1's "<card> (level N): +B damage on one spell." and each roll option's `@cardLevel` read as `params.bonus`. Every
  roll option must declare `value: "@cardLevel"` (v1 overwrites each value), else `v1-ambiguous`.
- `chooseEffects {count, options}` becomes a `choose` of exactly `count` different options and, per option in order, a `branch` applying its effect
  and reporting v1's "Gained <effect>: <benefit>." line (`presentation.explicitReport`). An option with `chooseTrait` asks a nested `choose` of the six
  traits and applies one effect per trait (`@choice` replaced in its modifiers' stats, the trait appended to its name); at most one option may ask.
- `specialAction: "vitality"`: see [Special card actions and permanent effects (I5)](#special-card-actions-and-permanent-effects-i5).

**Differences from v1.** Channel Raw Power and Transcendence ask their choices one after the other (v1 asked card and benefit, or benefits and trait,
in one dialog); Transcendence's dialog does not show v1's "They last until your next rest." sentence. Reports use the generic lines above. A converted
Vitality marks its card `permanentlyVaulted` (v1 recognized a used Vitality by the saved `vitalityBenefits`). The action never writes the state
`vitalityBenefits`: its legacy slot mirrors the sheet field, and v1's `migrateVitality` (host and browser) would add a second, marked `vitality-permanent`
effect to a sheet that has the benefits but no marked effect (double thresholds, double slot removal). The v2 effect carries no `vitality` marker, so
v1's Vitality save checks and removal markers do not apply to it; removing it in edit mode reverses its recorded grants (`removePermanentEffect`) and,
as nothing records the benefits, the card stays vaulted and its action is available again only to a fixed testing loadout. The v1 paths (`sorcerer.ts`, `view.ts`'s Codex swap, the host's `vaultSource` and
`SpecialCardActions`) were retired in task M.

**Pilot pattern.** A workflow that moves a card is one `moveCard` step with the primitives around it, not a handler. Reuse fixtures in
`j4-card-vaulting.test.ts`: "Stone Pact" (a class feature vaults a chosen card and clears Stress equal to its level), "Mirror Gate" (a card of another
domain swaps with a vault card), "Mirror Ward" (a roll trigger vaults its card for good) and "Primal Boon" (chosen effects as `choose` + `branch` +
`applyEffect`, one choice). Parity: `j4-card-vaulting.test.ts` runs v1's `channelRawPower` and `chooseActionEffects` and the v2 runtime on the same
sheets; `AutomationBatchJ4Test` replays the pinned batches (`j4-card-batches.json`) on the host and compares Vitality with v1's
`SpecialCardActions`. The Counterspell scenario applies its card move without the posted roll the real batch names.

### Transformations (J1)

Task J1 migrates v1's Wildshape (`Automation.beastforms`, `beastformFree`; `ActionDef.beastform`, `evolution`, `assumeBeastform`;
every `BeastformDef` field; `EffectDef.beastform`, `weapon`, `features`) with **steps, not a registered handler**, as H1, J0 and K2
did: the backlog's `wildshape-transformation` behavior is a form declaration and a transformation step whose family, label, forms,
costs and durations are data, and the composed effect is an ordinary effect with three new fields. Nothing is keyed to the Druid,
Beastform or a feature name in the runtime, the sheet or the host. Floor 846 (844 before J1, after K1): Puddleduck's Fins and the Yeti Coat.
The Druid class entry converts its Beastform and Evolution features (since G3x every category converts; historical:) one category whose features waited on other
owners (Armored Sentry's Cannonball `featureAction`, G3, and Armored Shell's effect `mitigation`, L). Epic Aquatic Beast converts
since L2a and Household Friend since K1. Deadly Raptor converts with the Mythic Aerial Hunter form.

**`form {group, name, tier, examples?, trait?, bonus?, evasion?, damage?, range?, advantages?, features?, evolved?, hybrid?}`** (a
declaration: directly in an unconditional passive rule, code `context`, message `form and formWaiver must be directly in an
unconditional passive rule`; a source declares a name once per family, code `duplicate`) is one form of the family `group` that the
source makes available. It is v1's `BeastformDef` field for field: `evolved {maxTier, damage, trait, evasion, increaseDie?}` builds on
an ordinary form of at most `maxTier` the player picks; `hybrid {count, maxTier, advantages, features, stress}` combines `count`
ordinary forms of at most `maxTier`, choosing that many of their advantages and features, for `stress` more Stress. Each feature
(`FormFeature {name, text, automation?, ends?}`) is a nested source validated as its own automation; its `ends` are end conditions
the composed effect gains while it holds the feature (holder events only, no `unlessOption`; codes `context`).

**`formWaiver {group, forms}`** (the same declaration rule): while the source is active, a transformation of `group` into one of
`forms` does not pay its waivable Stress.

**`transform {group, label, evolution?, form?, catalog?, stress?, duration?}`** (action rules only, code `context`, `transform
requires an action rule`; `catalog` needs `form` and `evolution` excludes `form`, code `value`):

1. The forms are the `form` steps of `group` declared by the character's active sources in source order (the running source
   included), or with `catalog` those of the served class catalog (`RuntimeContext.catalogForms`: the sheet reads the class
   compendium, whose v2 class features declare `form` steps and whose v1 features' `beastforms` are converted one category at a
   time; a category that does not convert yet is not offered, and the console names it and the field that blocks it). Without the provider the step fails `unavailable`.
2. A fixed `form` must be an ordinary form (`The class catalog has no <form> <label>.` otherwise, code `unavailable`). Otherwise the
   run asks the `transform` interaction (`TransformRequest {prompt (the rule label), label, evolution, tier, forms}`) for a
   `TransformChoice {form, base?, categories?, advantages?, features?, trait?}`: v1's Beastform dialog (`chooseForm`,
   druid-view.ts), which keeps itself open with the problem when the step would refuse the choice.
3. The effect is composed as v1's `buildBeastform` composes it (`composeForm`, transform.ts), with v1's messages (the label in place
   of "Beastform"; code `interaction`): key and name `<label>: <form>[ (<base>)]`, kind buff, `duration` (default manual), stacking
   `replaceKey`, `group` the family (so it replaces the previous form), v1's text, the passive rules `modifiers-0..n` (the trait
   bonus, the Evasion bonus, an evolved damage bonus as an automatic damage `rollModifier`, Evolution's +1 to the chosen trait),
   `ends` from the chosen features, and:
   - **`Effect.weapon {name, trait, damage, damageType, range, slot, hands, tier}`**: while held it replaces the holder's active
     weapons (browser `activeWeapons`, host `BrowserStatRules`, `weaponDie`/`weaponName`/`weaponRange`). The host stores it with
     `generated: "effect"` (not unequipped, no attachments, the character's own weapon in roll identity).
   - **`Effect.features [{name, text, automation?}]`** (1-32): the form's advantages feature (`<label> Advantages`, v1's optional
     Duality advantage option converted) and the chosen form features. Each is a nested source `effect:<id>/feature:<index>`
     (kind `effectFeature`, already a source instance since task B) counted by `activeFeatures`, `hasFeature` and the host's feature
     lookup. An effect an action rule of such a feature applies to its own character lasts only while the form does (its `while`
     gains `hasEffect("<form key>")`, v1's `requiresEffect`), and the form keeps the damage rules of the first chosen feature that has
     any (v1 copies one feature's `damage` onto the form effect; a v2 effect feature's passive `damageRules` apply as any source's).
   - **`Effect.transformation {label}`**: the holder cannot cast domain-card spells (`Cannot cast domain spells in <label>`), the
     sheet shows the effect on its own page named `label` with `Drop <label>`, and it ends when the last Hit Point is marked (browser
     `syncEffectDependencies` and damage application, host `DruidEffects.normalize`), as v1's `beastform` flag. These readers treat a
     v1 Beastform effect and a v2 transformation alike (`isTransformationEffect`).
4. The waivable `stress` is paid after the choice, unless the transformation is neither Evolution nor fixed and an active source's
   `formWaiver` (else a v1 item's `beastformFree`, `RuntimeContext.legacyFormWaivers`) covers the form; a hybrid's own Stress is
   always added (one `spend`). The step applies the effect and reports v1's lines: `<waiver source>: no Stress marked for this
   <label>.` and `Transformed into <form>[; Evolution: +1 <trait>].`, or for a fixed form `Transformed into <form>[ for the scene].`
   The sheet shows the step's `stress` as the action's cost and blocks the row while it cannot be paid, before the dialog, as v1's
   `actionBlocker` does whatever the waiver.

The host checks the effect's shape only (`AutomationBatch.validateEffect`: the weapon's fields and damage dice, 1-32 features with a
name, a text and an automation object, a transformation label), as for every client-composed effect; nothing is posted before a
roll, and no host round trip precedes the dialog. Additive wire change: `OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION`
are unchanged.

**Saved state.** v1 keys a Beastform feature's usage by its name (`feat:<name>`). The saved record of a feature of an effect that is
gone moves to the next feature of that name of a transformation form (an effect with `transformation` and `group`) whose family a
`form` of the sheet's v2 sources declares with that feature (`syncAutomationState`), keeping only the slots the new feature declares,
so a form's once-per-rest action (Bird's-Eye View) stays spent when the character transforms again and records of replaced forms do
not pile up. An effect that is not such a form never takes the record. Saved records name only their source's kind and name, so the
record's own family cannot be checked.

**v1 conversion.** `Automation.beastforms` (class and transformation features only) becomes the passive rule `beastforms` with one
`form` per category, group `beastform`; numbers must be whole (v1 adds fractions unrounded), damage must be weapon damage dice and
names and advantages unique (`v1-bounds`, `v1-shape`, `v1-ambiguous`). Each feature's automation converts as its own source; a
feature named Fragile gets `ends: [{event: "damage.after", when: "event.damage.amount > 0 && event.damage.severity >= 2"}]`, which is
v1's name-keyed `endOnDamage: 2` written as data. `damageTypeChoice` on a form feature is inert in v1 and rejects. `beastformFree`
(items and consumables only) becomes `beastform-free` with one `formWaiver`. A `beastform` action becomes its common steps and a
trailing `transform {group: "beastform", label: "Beastform", stress}` whose `stress` is the action's Stress cost (a whole number;
it is no longer a `spend`); an `evolution` action keeps its costs as spends and gets `transform {evolution: true}`;
`assumeBeastform {form, until}` becomes `transform {form, catalog: true, duration: until}`. The fields v1's sheet handles on their
own path instead (`actionRoll`, `damage`, `target`, `check`, `chatBenefits`, `selectAmount`, `hostOwned`, the Druid, Warlock, Brawler,
summon and special-card fields...) reject beside them, as does `assumeBeastform` beside `beastform` or `evolution` (v1 takes the item
path). Without steps of the action's own, the rule has `presentation.explicitReport` (v1 logs no line for the form effect it adds or
replaces). An authored effect converts `beastform` to `transformation {label: "Beastform"}`, `weapon` (no automation; `generated` is
dropped) and `features` (each its own source; their `damage`/`damageTypeChoice` reject, as v1 reads damage rules only from weapons
and effects; on a Beastform effect, what a feature's action applies is linked to the effect as above). the v1 druid.ts paths were retired in task M; `freeBeastformItem` also reads a v2 item's `formWaiver`, and `catalogBeastforms` a v2 class catalog's forms.

**Parity.** `j1-transform.test.ts` runs v1's `buildBeastform`, `transformBeastform`, `assumeBeastform`, `freeBeastformItem` and
`actionBlocker` on the same Druid sheets: the composed effect equals `convertV1Effect` of v1's effect plus its converted weapon and
features for every ordinary form that converts, the evolved and hybrid forms and Evolution compose v1's effect and Stress, every
refusal has v1's message, the reports, costs, blockers and waivers match, and the sheet each leaves derives the same traits,
Evasion, thresholds, Proficiency, weapon, features and spellcasting. The batches are pinned in `j1-transform-batches.json`;
`AutomationBatchJ1Test` applies them on the host and compares the host's stat totals and last-HP drop with v1's sheet. Reuse fixture:
"Elemental Form" (its own family, label, tiers, waiver, Stress and feature end) in the same test.

**Differences from v1.** The run fails with the runtime's generic message when the Stress cannot be paid after the choice (v1:
"Cannot pay the transformation cost."). The report's cost line merges the transformation's Stress with the action's other costs as
v1 does, but the action's own step lines (a homebrew action with `steps`) come before it plus a `gained <form>` line. The form
effect's feature cards show no source line (v1 named the form). A form effect needs the host to commit (Online Play), as every v2
effect.

### Linked grants and source ends (K2)

Task K2 owns the backlog's `linked-grant` rows (Witch, Invisibility, lunar phases). Like H1 it uses **primitives, not a
registered handler**: an effect field the host reconciles across the party, and an end condition on the applying actor.
Converted: `EffectDef.endOnSourceSevere` and the `circle`/`moonbeam` kinds of `EffectDef.witchGrant` (floor 783, 779 before K2: Patron's
Mantle, Blood Maledict, Circle of Power and Moonbeam). The other K2 rows have named blockers (below).

**`Effect.linked {to: "party", effect}`.** While a party sheet holds a v2 effect instance with `linked`, the host
(`LinkedGrants.synchronize`, in `normalizeDeathChanges` after the effect lifecycle, so on every saved sheet change and
every G1 batch) gives every party sheet one copy of `effect`: the holder's own and offline characters' included. The party
is every campaign actor that is not disabled and has a saved player sheet (the map `normalizeDeathChanges` builds). A copy
is stored as a G1 batch stores an effect (the definition without `duration`, plus `id` `linked-<holder>:<grant id>`, `until`,
`source` = the grant's `source`, `sourceActorId` = the holder, `sourceKey` = the grant's `sourceKey`, empty `params`) and
`linkedFrom: "<holder id>:<grant instance id>"`. The grant records its recipients in `linkedRecipients` (the host keeps the
list its stored copy recorded, so a stale saved copy cannot reissue), and a recipient that removed its copy is not given it
again; a new activation (a new grant instance, for example after `replaceKey` stacking) grants again. A copy whose grant is no
longer held is removed. The copy lasts by its own `duration` and lifecycle like any instance. Validation (TS, Java, the shared
conformance fixtures, and the batch's `validateEffect`): the linked effect is a full effect, validated in place, without
`bindings` (nothing is evaluated for a recipient) and without its own `linked` (code `context`). A disabled holder's copies are
kept by `restoreDisabledSourceEffects`, as v1's. v1 `witchGrant: "circle"|"moonbeam"` converts to a grant whose `effect` is the
effect v1's `WitchEffects.linked` builds in code (Circle of Power benefits: +2 thresholds, +2 Evasion and an attack option +2 on
by default, until rest; Moonbeam benefits: a Spellcast option +1 on by default, until scene), with the grant's duration forced
to v1's (`rest`, `scene`) and circle's `tokenResource` required to be v1's fixed pool `circle-of-power`. Parity: the shared
fixture `k2-linked-grants.json` (`k2-linked-grants.test.ts` compares the recipient's derived values and roll option rows with
v1's linked effect through the v1 engine; `LinkedGrantsTest` checks the fixture's v1 effects against `WitchEffects` and the
v2 copies' totals against them through `BrowserStatRules`). `WitchEffects` ignores v2 grants and `LinkedGrants` v1 markers.

**Source ends (`ends[].actor: "source"`).** An end on the applying actor runs only on `damage.after` (validation code
`context` for another event or an `unlessOption`) and its `when` reads `event.damage.severity` only. The producer is the
host's damage notification of the applying actor (`/api/damage-taken`, which the browser sends after a hit of Severe or worse,
and the Bone/Valor damage path), where v1 removes `endOnSourceSevere` effects: `HostEffectLifecycle.afterSourceDamage` runs
`EffectLifecycle.endFromSource` on every active actor's stored sheet for the v2 effects whose `sourceActorId` is the damaged
actor, the actor's own sheet included, then settles. The holder's own `damage.after` (browser `endEffects`, host `end`) never
runs a source end. v1 `endOnSourceSevere: true` converts to `{event: "damage.after", actor: "source", when:
"event.damage.severity >= 3"}`; on a host-run action it is rejected (`v1-host-stacking`: v1's host also removes the same
caster's and source's effect from every character before applying it again, which is `exclusiveSource`'s replacement below).
Parity: `LinkedGrantsTest` against v1's removal predicate (`OnlineSessionServer.v1EndsOnSourceSevere`) for every holder,
applier and severity. Difference from v1: v1's browser also ended its own unsourced copy at once, offline too; a v2 instance
always names its applier, so the host ends it when it hears of the damage (Online Play only, after the damage report).

**Host-linked actor data (the interface for `ActionDef.target`, `transferHope`, `distributeHope`, `exclusiveSource` and
`requiresSourceEffect`).** The host half exists: the party map of `normalizeDeathChanges` (current stored sheets, in the store
transaction of the change) is what `LinkedGrants` reads. The browser half is specified here; task K7 built it (see [Host-linked actors (K7)](#host-linked-actors-k7)):

- *Data.* The host adds `linkedActors: [{id, name, connected, sheet, tracks?: {hp, stress, armor, hope}, effects?: [{id, key,
  source, sourceActorId, group, protected}]}]` (every active campaign actor; `sheet: false` actors, such as NPC tokens, carry
  identity only) to the feature state it already sends after each change and on joining, so the sheet always holds a current
  copy and no host request precedes an action or a roll. The sheet turns each into an `ActorSnapshot` in `state.actors`
  (other stats read 0, as `claimSourceSnapshot`) and its `connected` into `ctx.party`.
- *Targets.* `selectTargets.from` gains `anyActor` (v1 `anyActor`: every active actor); `connectedParty` is v1 `actor` and
  `allActors` v1 `allActors`. v1's prompt-free `party`/`allActors` modes need an actor-collection expression (proposed
  `party(connectedOnly)`, in evaluate.ts, the host evaluator and the conformance fixtures) iterated by `forEach`.
- *Batch.* An `applyEffect`/`removeEffect` whose holder, or a core-track `change` whose target, is another actor is accepted
  when a step of the run's rule names an actor value and the actor is active; the host loads those sheets into the batch and,
  as for G3c's inviting character, applies track changes to the live sheet with a recomputed `after` (a Hope gain that no longer
  fits is refused with 409, where v1 answered 400).
- *Stacking.* `exclusiveSource` becomes a stacking mode `replaceSourceEverywhere` (the host removes the same caster's and
  source's effect of that key from every party sheet before applying), and `requiresSourceEffect` a `while` condition
  `hasSourceEffect(key)` the host evaluates against the sheet of the effect's `sourceActorId`, the activation being the grant
  instance id the claim recorded.
- With these, `transferHope` is `selectTargets {from: connectedParty, includeSelf: false, max: 1}` + `requestAmount` (1 to the
  smaller of the actor's Hope and the target's Hope room) + `change clear hope` + `change gain hope {target}`, and
  `distributeHope` a `selectTargets` of up to N other connected characters with a `forEach` of `requestAmount` and `change gain`.

**Not converted (named blockers).**
- `witchGrant` `talisman`, `lifeblood`, `runeWard`, `sprites`, and `witchLinked`/`activationId`/`ActionDef.witchAction`
  `talisman`/`lifeblood`: the linked effect goes to the holder of a transferable inventory item the host creates
  (`witchTalisman`), or every recipient spends the caster's pool through a mirrored resource (`talisman-tokens:<key>`), and
  every one of those effects carries incoming-damage mitigation (task L). Proposed after L: `linked.to: "itemHolder"` with a
  host-created item row, and a recipient pool binding to the grant holder's pool.
- `Automation.lunarPhases` and `witchAction` `lunarRoll`/`lunarAdvance`: express as `roll` 1d6 (or the face state + 1) +
  `branch` per face + `applyEffect` (group `lunar-phases`, duration session) + a face state, but the only entry's face-1 effect
  carries mitigation (L), and the row also carries the talisman forms.
- `EffectDef.linkedTokenResource` (Invisibility): the recipient's action roll option spends the caster's pool in the roll
  transaction (`InvisibilityEffects.spendSelected`), which needs the recipient pool binding above; its only user is also held by
  `ActionDef.target` (a roll trigger choosing any actor).
- `EffectDef.exclusiveSource`: every user is a host-run target action (held by `ActionDef.target`), see the interface above. Converted by K8
  (stacking `replaceSourceEverywhere`, see [Remaining host-linked workflows (K8)](#remaining-host-linked-workflows-k8)).
- `EffectDef.requiresSourceEffect`: needs `hasSourceEffect` (above); its entries are also held by L (Vital Ward) and K3
  (Conjured Steeds).
- `EffectDef.earthAuraGrant` (never authored): a host-applied watch rule of the Earth aura feature could apply and remove a
  grant whose `linked` is the Earth - Strength effect, but `DruidEffects.synchronizeEarth` already serves the v2 aura and
  channel effects (I7) by name and would grant twice; it converts with that catalog change now that the host's v1 reads are retired
  (M3).

### Splendor workflow (K3)

Task K3 owns `ActionDef.splendorAction`, `otherPlayerOnly`, `benefitsPerAmount` and `excludeSourceActor`. Like J3 it uses
**primitives, not a registered handler**, and converts the one kind that touches only the acting character (floor 837, 836 before K3, after J2).

**Converted: `splendorAction: "sunlight"` (Stunning Sunlight).** On a roll trigger (v1 resolves it only after a roll) the rule is
an after-roll rule of its card (`on: source:card:Stunning Sunlight`, v1's `successIfKnown` gate and `rollSection`) that also requires
the Spellcast tag and no reaction tag, as v1's host does. Its steps: `requestAmount` of Hope (1 to the Hope held, "Not enough Hope"
otherwise, the dialog's bounds), `spend` of that Hope, a report line, `roll` 3d20+3 and 4d20+5 (the damage of the targets that
succeed and fail the Reaction Roll), and one report line per result with the faces and total. The converter rejects every other field
of the trigger (v1's host ignores them) and `hostOwned` missing (`v1-ambiguous`). `splendorAction` joins `SEND_ROLL_PREEMPTED_BY`
(carried item D2-c1). Differences from v1: the report reads "spent N Hope" and "That many targets make a Reaction Roll (14)."
instead of v1's one line "Spent N Hope: that many targets make a Reaction Roll (14).", and the dice are rolled by the sheet, like
every v2 roll, not by the host. Parity: `k3-splendor.test.ts` (availability against `availableRollTriggers` plus the host's Spellcast
check, the amount bounds, and a restatement of `resolveSplendorAction`); the pinned batches `k3-sunlight-batches.json` are replayed
by `AutomationBatchK3Test` and `OnlineSessionServerTest.splendorSunlightV1HostRollsBothDamageCasesAndMatchesTheK3Fixture` runs v1's real host
on the same Hope. A Copycat-borrowed Stunning Sunlight (roll tag `card:Copycat/Stunning Sunlight`, which v1's host accepted) still offers and runs the rule (`k3-splendor.test.ts`). No v1 on-load migration reads the entry.

**Not converted.** Of the nine entries that use the K3 fields, Stunning Sunlight converts and eight stay v1: six carry a `splendorAction` (Healing Hands, Second Wind, Salvation Beam, Invigoration, Zone of Protection, Resurrection; code `v1-splendor`, owner K, checked before any other field of the source), and two are held by another K3 field (Conjured Steeds, `benefitsPerAmount`; Reassurance, `otherPlayerOnly`). Blockers:
- `healingHands`, `secondWind`, `salvation`, `invigoration` (and so `excludeSourceActor` of a target action): each writes the
  sheet of another character the caster chooses (heals HP or Stress, marks a once-per-long-rest effect on the patient, restores a
  spent use of any feature). They need the host-linked actor data specified in the K2 section (`ActionDef.target`: `linkedActors`,
  `selectTargets.from: anyActor`, cross-actor `change`/`applyEffect` in the batch) and, for Invigoration, a cross-actor use restore
  that also lists v2 use counters (the carried R2 note: `splendorLimitedFeature` reads only v1 `usage`). Proposed with that data: Healing
  Hands is `selectTargets {from: anyActor, includeSelf: false, max: 1}` + `change clear` on the target + `applyEffect` of the lock
  effect (until long rest) with a `require` on `hasEffect` of the target.
- `zone` (Zone of Protection) and `benefitsPerAmount` (Conjured Steeds): an effect of the allies lasts while the caster holds a source
  effect (`requiresSourceEffect`, needs `hasSourceEffect`, see K2) and Zone's effect carries protection mitigation (task L2b
  `protectionZone`); Conjured Steeds' benefit count per Hope spent is the same invitation with a count (`invite.maxClaims` from an
  amount) once `hasSourceEffect` exists.
- `resurrection` (converted by K8, see [Remaining host-linked workflows (K8)](#remaining-host-linked-workflows-k8)): vaults its card permanently on a d6 of 5 or lower. J4's `moveCard {operation: "vault", permanent: true}` now exists, but v1 also sets the sheet flag `resurrectionVaulted`, which `SplendorActions.preserveSave` uses to restore the card against a stale save; a v2 move sets only `permanentlyVaulted`. Follow-up (not done here): convert with a `roll` d6, a `branch` on 5 or lower and `moveCard`, and let `preserveSave` guard a card marked `permanentlyVaulted` without the flag.
- `otherPlayerOnly` (Reassurance; converted by K8 as proposed here): the card converts otherwise (an after-roll `audience: "ally"` rule with a Duality reroll), but v1 also
  refuses a roll posted by any character of the same player, not only the acting one. Proposed reusable extension: `audience: "otherPlayer"`
  (a roll whose poster is another player), decided by the sheet from the message's `fromId` and its own player and by the host from the
  roll's `fromId` and the actor's owner, in `validate.ts`, the JSON Schema, the Java validator, the conformance fixtures, `rollbuttons.ts` and
  `AutomationBatch` (the audience check).

### Help an Ally (K1)

Task K1 owns the backlog's `host-roll-modifier` rows (Help an Ally). Like H1 and K2 it uses **primitives, not a registered
handler**: Help an Ally stays a core move with its core dialog and host announcement, and JSON defines the ways to help, the dice,
the costs, the helper's extras and the consumption. Converted: `ActionDef.helpAlly`, `Automation.helpAllyDie`, `helpAllyEvasion`,
`helpAllyExperience`, and the host-written `EffectDef.helpAlly` and `RollOption.helpAllyDie` (floor 844, 837 before K1: Love Guard,
Heavenly Aid, Enchanted Aid, Epic Poetry, Eloquent, Runic Adrenaline and Tactician; Heavenly Aid's entry stays in
`rewrite-catalogs.ts` `HELD_BACK` with the other Summoner subclasses).

**Steps.**
- `helpAlly {die, spellcastOnly?}` (`die` one of 4, 6, 8, 10, 12, 20, 100): the rule is a way to Help an Ally. Directly in an action
  rule, at most once (code `context`, TS and Java validators and the shared conformance fixtures). Its run emits `{type: "helpAlly",
  source, die, spellcastOnly?}`. The sheet runs such a rule only from the core Help an Ally dialog (its button opens the dialog with the
  rule selected, `V2SheetOptions.helpAlly`, as v1's help action button does; `v2RunAction` refuses it): the dialog lists the active
  sources' help rules beside v1's help actions (`v2HelpChoices`, with their cost and blocker) and commits the chosen rule
  (`v2HelpAlly`) with the ally's Online Play ID added to the operation (`ally`) and no report (`reports: []`).
- `helpDie {die}`: a passive declaration; while its rule applies (its condition holds, its source is active), help this character
  gives uses at least that die. The dialog (`v2HelpDie`) and the host (`PassiveStatFold.activePassiveOperations`) read it beside v1's
  `helpAllyDie` overrides.
- `helpExperiences` and `helpEvasion {amount, counter}`: host-read markers, directly in an unconditional passive rule (code `context`).
  `helpExperiences` offers the ally the helper's Experiences. `helpEvasion` names a counter of its source with a literal maximum (codes
  `reference`, `value`): the first help with a Hope cost while the counter has a use left spends that use (in the source's saved state)
  and gives both characters `amount` Evasion until the end of the scene (v1's Helper effects).
- `dualityDice {operation: "helperDie", size}` (before a roll, an advantage die size): a helper's advantage die. It votes for advantage
  (`RollVotes.helpers` counts it apart from the roller's own) and folds into `BeforeRollFold.helperDice`.

**Host.** `AutomationBatch` accepts one `helpAlly` operation per batch from its run's source: the run's rule must be an action rule
with a `helpAlly` step of the same die and restriction (403), the ally another active character with a saved sheet (loaded into the
batch). `OnlineSessionServer.giveHelp`, shared with v1's help request (`resolveHelpAlly`, kept for v1 sources and the standard help),
raises the die by the helper's v1 and v2 declarations, adds the helper's Experiences, gives the helper armor's Evasion (v1 usage or the
v2 counter) and posts v1's `helpAlly` announcement in the batch's transaction. Every help it gives, v1 request or v2 batch, is a v2
effect (`HelpAllyRules.v2Effect`, `helpAllyEffect` in convert-v1.ts, the shared fixture `k1-help-ally.json`): key and ID
`help-<uuid>`, source "Help an Ally", `sourceActorId` the helper, and one optional before-roll rule `help`, on by default, on `action`
(`spellcast` for a Spellcast-only help) and never on a reaction or damage roll, whose steps are an inline Experience choice (only with
Experiences: "No Experience" or one of them, which costs the ally 1 Hope and adds its modifier), the `helperDie` and the removal of the
effect.

**The ally's roll (no host round trip before it, user decision).** The roll is sent through the ordinary roll path: the roll dialog adds
each selected helper die as its own contribution (labelled with its help effect's name, rolled only when the roll has advantage, beside
the roller's own advantage die when the roller ticks "Also roll your own advantage die"; otherwise listed as consumed with expression
`0`) and names them in the request's `advantagePool {labels, sourceKeys}` (`addHelperDice`). The host (`HelpAllyRules.pool`, a Duality
action roll only, every label a contribution of the roll) records `helpAlly {highest, helpers, sourceKeys, labels}` on the roll and
keeps only the highest of the roll's single advantage dice (`refreshPool`, which also runs after a later dice edit, as for v1's help).
The help effect's removal (and the Experience's Hope) commit with the roll's other options after the send. A stored v1 help effect
keeps v1's transactional roll until used (one roll cannot use both kinds; the dialog blocks it), and converts with
`convertV1HelpEffect` (exact host shape only) for the one-time migration.

**Differences from v1.** The helper's Experiences are an inline choice on the help option's row instead of separate exclusive rows,
and the chosen Experience's contribution is labelled like the help option. v1's host refused an Experience used without the help option (v2's inline choice cannot
separate them) and checked the roll on the host before rolling; v2 rolls first and the host does not re-check the roll's
help (user decision: no anti-cheat checks). The help effect is not protected against sheet edits as v1's was (`validateEffects` reads v1
effects only). The v1 help action's `sendRoll`, `report` and `steps` were never used by v1 and are documented no-ops.

**Wire and compatibility.** Additive: `helpAlly` is a new batch operation and `advantagePool` a new optional roll field; a v2 help effect
exists only on a host that builds them, which also pools the roll, so no capability flag is needed. `OnlineProtocol.VERSION` and
`RemoteCompatibility.VERSION` are unchanged.

### Host-linked actors (K7)

Task K7 builds the browser half of the host-linked actor data K2 specified (see [Linked grants and source ends (K2)](#linked-grants-and-source-ends-k2))
and converts what it unblocks, with **primitives, not a registered handler**: `ActionDef.target: "actor"`, `transferHope`, `distributeHope`,
`excludeSourceActor` of a target action and the Splendor healing kinds `healingHands`, `secondWind` and `salvation`. Floor **887/994** (875 before
K7): Tidekin, Sparing Touch (Divine Wielder), Regeneration (Warden of Renewal), Hearthborne, Nursewood Sap, Pure Crystal, Healing Strike,
Mending Touch, Healing Hands, Second Wind, Salvation Beam and the `summoner` class entry convert; the Summoner subclass entries
J0 held (the Necromancy mastery since L2b) and Heavenly Aid (K1) are released from `rewrite-catalogs.ts` `HELD_BACK`, since the class entry that shares their circle pools is v2
now (`HELD_BACK` is empty).

**Data (`linkedActors`).** The host sends every client a copy of each active campaign actor with a saved player sheet (`LinkedActors.snapshot`):
`{id, name, level, hp, stress, hope, armorTrack ({on, slots} each), permanentHp, lockedHp, effects: [{id, key, source?, sourceActorId?, group?,
protected?}]}` (an effect's `key`, else a v1 effect's name; `source` its `sourceKey`; `protected` a permanent effect; `lockedHp` the sum of its
effects' locked HP). A DM-managed effect is never listed (a secret curse's name stays private; no automation reads another character's DM
effects), though its locked HP counts. The message `{type: "linkedActors", full: true, actors, removed: []}` always carries the whole set: on
joining (after `hello`) and after every change of a sheet (`sheetChanged`, so every save path and batch). The host keeps the copies in memory while
clients are connected (built from the store when the first client joins, then updated from each saved sheet, the batch's or feature action's own
sheet where the caller has it), builds and enqueues every set under the server lock (so a joining client's set and a later change's set stay in
order), and queues it under one outbox key (`sendLatest`), so a newer set replaces one still queued and a burst of saves queues one message per
connection. No host request precedes an action or a roll. The sheet keeps the copies (`v2-host.ts` `applyLinkedActors`) and turns the party members' copies into actor snapshots
(`linkedActorSnapshot` in dispatch.ts; derived stats and traits read 0, as a claim's inviting character) that every run of the sheet's context holds
in `state.actors` (`V2SheetOptions.actors`, `SheetViewOptions.v2Actors`), each with its member's `connected`. Additive: an older client ignores the
message; `OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION` are unchanged.

**Expressions.** The actor shape gains `effectKeys` (`array<string>`, at most 1000): the keys of the effects the actor holds, as the snapshot lists
them (TS and Java validators, `actorRecord`, `HostActor`, the shared validation and evaluation conformance fixtures). A rule reads another
character's effects through it (`contains(locals.target.effectKeys, "...")`).

**Batch.** Nothing new is needed on the host: a `change` of another actor's core track and an `applyEffect`/`removeEffect` held by another actor
already load that actor's stored sheet into the batch (`automationBatchTargetIds`, an active actor with a saved sheet, else 403) and apply to it
in the batch's transaction; the staged `before` must equal the live sheet and `after` follow from it, so a change staged from a stale copy is
refused (409, "The resource changed while this workflow was running") and the sheet refreshes from the next copy. An effect the batch applies to
another character names the acting character as `sourceActorId`. Every changed sheet is saved, normalized and sent (`sendFeatureState`, which
also sends the new copy).

**v1 conversion.**
- `target: "actor"` (action or roll trigger): after the costs and uses (which v1's sheet checks before it asks; nothing commits before the run
  completes), `selectTargets {from: "connectedParty", includeSelf, min: 1, max: 1, as: "targets"}` (`includeSelf` false with `excludeSourceActor`
  or `transferHope`), then a `forEach` over the choice whose steps are the action's own steps with `target: locals.target` on each core track
  `change` and each `applyEffect`/`removeEffect` (`retarget`). Only fields v1's host applies beside a target convert; a step amount with `@`
  (which v1's host reads from the target's sheet) and a custom resource change are rejected (`v1-ambiguous`).
- `transferHope` (with `target: "actor"`, Close-Knit): in the target's loop, `require` room for Hope ("The ally cannot receive that much Hope."),
  `requestAmount` 1 to the smaller of the character's Hope and the target's Hope room, `spend` that Hope and `change gain` it for the target.
- `distributeHope: N` (Aid of the Spirits): `selectTargets {from: "allActors", includeSelf: false, min: 1, max: N}` (v1 lists every other
  active player character), then per recipient `require` Hope room, `requestAmount` (1 to the smaller of `N - count + 1` and the room) and
  `change gain`, collected; a `require` of at most N in all ("Distribute 1 to N Hope."); then the action's own steps.
- `splendorAction: "healingHands"` (after its card's Spellcast roll): v1's host reads only the resource of its one clear step and charges 1 Stress
  (the converter requires that cost and step); `selectTargets {from: "allActors", includeSelf: false}`, `require !contains(locals.target.effectKeys,
  "Healing Hands recovery")` (v1's message), `applyEffect` of that debuff on the target until its long rest, and `change clear` of 2 on a critical
  or a total of 13 or more, else 1. A failed-only trigger reads its own `difficulty` (v1 `validateTrigger`; `triggerGates`).
- `secondWind`: a `choose` of 1 HP or 3 Stress before the use; the action clears it on the character; after an attack (the roll trigger) a roll
  with Hope or a critical (`event.roll.critical || event.roll.hope > event.roll.fear`, v1 `SplendorActions.hopeful`) lets the player choose any
  character with a saved sheet, the character included.
- `salvation`: `selectTargets {from: "allActors", includeSelf: false, max: 100, filter: candidate.tracks.hp.marked > candidate.tracks.permanentHp.marked}`,
  then per ally a `require` of unmarked Stress, `requestAmount` (1 to the smaller of its HP above its permanently marked HP and the caster's
  unmarked Stress, which falls as the loop marks it), `change clear` HP (`as: healed`) and `spend` of that much Stress.
- Named blockers (code `v1-target`, owner K; K8 converted `anyActor`, `party`, `allActors` and the stacking, see [Remaining host-linked workflows (K8)](#remaining-host-linked-workflows-k8)): `target: "anyActor"` (any actor, NPC tokens included, which carry no copy; every catalog user also
  needs `exclusiveSource`, the host removing the same caster's effect from every character: proposed stacking `replaceSourceEverywhere`) and
  `party`/`allActors` (every member without a prompt: proposed actor-collection expression `party(connectedOnly)` iterated by `forEach`).
  `endOnSourceSevere` on a target action keeps `v1-host-stacking` (owner K, the same proposed stacking). Invigoration keeps `v1-splendor`: a
  cross-actor use restore (a batch operation restoring another character's v1 usage or v2 counter) and its action's Hope dice, which v1's host
  rolls by the card's name.

**Invigoration and v2 counters (the R2 carried item).** v1's Invigoration (still v1) lists and restores a spent use of a v2 source too: its host
listing (`/api/splendor/<id>`) adds each saved v2 counter with a use spent and a rest, scene or session reset, keyed `v2:<source key>/<counter>`
(`SplendorActions.v2CounterKeys`, `v2LimitedFeature`: the source's saved name, its row's text and the counter's literal maximum), and the restore
lowers that counter's `used` by one.

**Differences from v1.** The target is chosen in the run after the costs (v1's sheet asked for it before the host paid; a cancelled choice pays
nothing in either). Close-Knit asks for the target before the amount. Report lines follow the v2 runtime ("Ally: cleared 1 HP", "spent 2 Hope")
instead of v1's ("Ally: Cleared 1 HP.", "Gave 2 Hope to Ally."); Salvation Beam reports a Stress line per ally, not one total. A Salvation Beam
amount above an ally's recoverable HP (locked HP, which expressions do not read) heals what it can and charges only the HP cleared, where v1 refused
it. The Healing Hands lock is an ordinary v2 effect: not restored by `SplendorActions.preserveSave` against a sheet edit (user decision: no
anti-cheat; the K1 help effect is the precedent). A refusal of a stale copy answers 409 where v1 answered 400.

**Parity.** `k7-host-linked-actors.test.ts` runs each converted entry on a v2 sheet with linked party members and compares the result with a
restatement of v1's host (`applyFeatureSteps`, `resolveFeatureTargets`, `resolveSplendorAction`), and pins the batches in
`k7-host-linked-batches.json`; `AutomationBatchK7Test` replays them on the host on the start sheets (every character's tracks, effects and the
Summoner's circles as v1's host left them), refuses a stale copy (409) and a target missing from the batch (403), and checks
`LinkedActors.snapshot`. The v1 host tests of these entries drive v1's feature endpoint and are pinned to the v1 catalog
(`OnlineSessionServerTest.V1_ENGINE_TESTS`); `splendorInvigorationRestoresASpentUseOfALiveV2SourcesCounter` covers the live Invigoration restore,
and the K7 tests run their shared uses (Sparing Touch, Mending Touch: `aSharedUseIsSpentOnceAndASecondUseIsRefused` on the host) and configured
report texts (Close-Knit) on live v2 sources. A configured report line with an unknown placeholder, which v1 printed literally, is rejected by the
converter.
The released Summoner entries are covered by J0's batches (`j0-summon-batches.json`, regenerated with the v2 class entry) and, for Hallowed
Hope's extra Hope die, `AutomationBatchG2eTest`.

### Remaining host-linked workflows (K8)

Task K8 converts the K rows and blockers that the agreed primitives, plus four small reusable extensions, express, with **primitives, not a
registered handler**: `EffectDef.exclusiveSource`, `ActionDef.otherPlayerOnly`, the `party`, `allActors` and `anyActor` targets, a host-run
`endOnSourceSevere` and the Splendor kind `resurrection`. Floor **912/994** (904 before K8, after L2c): Halfling (Luckbringer), Skykin (Eye of the
Storm), the `bard` class entry (Rally), Reassurance, Resurrection, Book of Ava (Tava's Armor), Book of Sitil (Parallela) and Wall Walk convert and
are rewritten in the maintained catalogs.

**Extensions** (each in `schema.ts`, the JSON Schema, both validators where a constraint applies, and the shared conformance fixtures):
- *Roll audience `otherPlayer`* (v1 `otherPlayerOnly`): an after-roll rule for a roll that another player posted. The sheet decides it from the
  message's `fromId` and the viewing player (`RollMeta.otherPlayer`, set by `postedRoll` for another character's roll; `rollbuttons.ts` passes its
  player to `v2RollActions`); the host from the roll's `fromId` and the acting character's owner (`AutomationBatch.PostedRoll.otherPlayer`, 403 "This
  feature only applies to another player's roll."). v1 `otherPlayerOnly` beside audience `ally` or `any` converts to it; beside `self` it is rejected.
- *`selectTargets {all: true}`*: every candidate without a prompt (v1 `party`: every character of a connected player; `allActors`: every character
  with a saved sheet; both include the acting character). Fewer than `min` fail as for a prompt; more than `max` fail the run (`choice`).
- *`selectTargets from: "anyActor"`* (v1 `anyActor`): every active actor, NPC tokens and characters without a saved sheet included. The Online Play
  sheet adds every other active actor of the campaign without a host-linked copy as an identity-only snapshot (`sheetless`, `sheetlessActor` in
  evaluate.ts), offered by `anyActor` alone, as v1's picker listed the campaign's actors (no new data crosses the wire). Reading its level, stats or
  tracks, or changing a track, fails (`reference`, "<name> has no character sheet"). The host accepts a batch whose operations name such an actor only
  to apply or remove its effects, and starts its sheet empty, as v1's `storedSheet` did; anything else still refuses (403). Such a sheet holds no
  character data (`LinkedActors.hasCharacter`: no HP track), so the host sends no copy of it: a player's character that received an effect this way
  stays identity-only, offered to `anyActor` alone, never as a party, allActors or Salvation candidate.
- *Effect stacking `replaceSourceEverywhere`* (v1 `exclusiveSource`, and `endOnSourceSevere` on an effect v1's host feature action applies): the
  same caster's effect of that key and source is removed from every character before it is applied, so one character holds it at a time. Only on
  an `applyEffect` step of an action, roll or claim rule (code `context`, TS and Java). The run replaces it on the holder as `replaceSource`; the
  host loads every other active character's saved sheet that holds one and the batch removes it there (`AutomationBatch.removeCasterEffects`: same
  key, `sourceKey` and `sourceActorId`; DM-managed and permanent effects stay), as v1's `removeSevereEffectsFromSource` swept every actor. The
  sweep removes only effects held before the batch (the run, only those held before the run), so one batch can give the caster's effect to
  several characters, as v1 swept once before applying to every target. Accepted difference: v1 swept every exclusive effect of that caster and
  source whatever its name, and DM-managed or permanent ones too; v2 sweeps only the same key and keeps DM-managed and permanent effects.
  A unique exclusive effect (Tava's Armor, Parallela) also removes any caster's effect of that name from the target first (a `removeEffect` step,
  v1's removal by name); the host now accepts removing another caster's effect from another character when a later operation of the same batch
  applies an effect of the same key to that character, and still refuses it otherwise (403).

**v1 conversion.**
- `target: "party"` / `"allActors"`: `selectTargets {all: true, from: connectedParty | allActors, includeSelf: true, min: 0, max: 100}` and a
  `forEach` running the action's steps on each (K7's `retarget`). `excludeSourceActor` beside them is rejected (v1 refused every use).
- `target: "anyActor"`: `selectTargets {from: "anyActor", includeSelf, min: 1, max: 1}` and the steps on the choice, as for `actor`.
- `exclusiveSource: true` on an effect of v1's host feature action (a host-run action, or a roll trigger with a target) and `endOnSourceSevere` on
  such an effect: stacking `replaceSourceEverywhere`. Elsewhere v1 never read `exclusiveSource` (rejected); a claimed benefit's or Spellcast
  success's `endOnSourceSevere` keeps `v1-host-stacking`.
- `splendorAction: "resurrection"` (after its card's Spellcast roll, as v1's host checks): `roll` 1d6, a report "Resurrection d6: N.", and on 5 or
  lower `moveCard {operation: "vault", permanent: true, locked: true}` of its own card (for a Copycat-borrowed Resurrection, the Copycat card, as
  v1), else "Resurrection remains available.". v1 also set the sheet flag `resurrectionVaulted`, with which `SplendorActions.preserveSave` kept
  the card vaulted against any later save. The new `moveCard.locked` (only with `permanent`; schema, both validators, conformance fixtures) is that
  marker made generic: the host marks the card `vaultLocked`, and `preserveSave` keeps a locked card vaulted as it keeps a flagged sheet's cards.
  Other permanently vaulted cards (a converted Vitality) are not guarded there, as v1 did not guard them there.

**Differences from v1.** Resurrection's d6 is rolled by the sheet, and the move's line "moved Resurrection to the vault permanently" stands for
v1's "Resurrection is permanently vaulted.". Report lines of party and allActors actions follow the v2 runtime, not v1's ("Ally: Gained 1 hope.",
"Gained no hope (already at maximum)."). A `party` target is a connected character with a host-linked copy
(v1 also listed a connected player's character without a saved sheet, whose empty sheet then failed every track step). The sheet does not show the
sweep of `replaceSourceEverywhere` on other characters before the host's next copy arrives (v1 never reported it either).

**Not converted (named blockers, K8 re-checked).**
- `requiresSourceEffect` / `activationId` (Conjured Steeds, Vital Ward, Zone of Protection) and `benefitsPerAmount` (Conjured Steeds): the claimed
  effect lasts while the inviting character holds the marker effect *of that cast*; a recast ends earlier claims (v1 compares the marker's id the
  invitation recorded). `hasSourceEffect(key)` alone cannot tell two casts apart. Proposed reusable extension: the host stamps an invitation's claim
  rules with the inviting character's current instance id of each effect key that a claim rule's effect names in `hasSourceEffect`, refuses a claim
  whose stamped instance is gone, stores it on the claimed effect, and the effect lifecycle (browser and host) evaluates `hasSourceEffect(key)`
  against the applying character's sheet and that instance; plus an expression-valued `invite.maxClaims` for Conjured Steeds (Hope spent − 1).
  Vital Ward is held only by this since L2c; Zone of Protection also by L2c's `protectionZone` and L2 (`resetValue`).
- `linkedTokenResource` (Invisibility): the recipient's action roll option spends the caster's token pool and the effect ends with the last token;
  needs a recipient pool binding to another character's source pool, spent in the recipient's roll commit. Its target and stacking convert.
- `witchGrant` talisman/lifeblood/runeWard/sprites, `witchLinked` and `witchAction` talisman/lifeblood (re-checked after L2c converted their
  effect mitigation): the linked effect goes to the holder of a transferable item the host creates, or every recipient spends the caster's pool
  through a mirrored resource; the item-held recipient and the recipient pool binding stay proposed as in K2.
- `lunarPhases` and `witchAction` lunarRoll/lunarAdvance (the face-1 mitigation converts since L2c): lunarAdvance reads the counter of the held
  lunar-phases effect, which the player can also edit on the card, and no expression reads another effect's state. Proposed: an
  `effectState(key, state)` expression (both evaluators, conformance fixtures); the roll is then `roll` + `branch` per face + `applyEffect` with the
  face as the effect counter's initial value.
- Shield Aura (its anyActor target and exclusiveSource convert): its effect's mitigation option `endEffectIfNoHp` (owner L).
- Invigoration keeps `v1-splendor` (cross-actor use restore and host-rolled Hope dice).

**Parity.** `k8-host-linked-workflows.test.ts` runs each converted entry on a v2 sheet with host-linked party copies and NPC tokens and compares it
with a restatement of v1 (`resolveFeatureTargets`, `applyFeatureSteps`'s die, `rollbuttons.ts`'s otherPlayerOnly gate, `resolveSplendorAction`),
and pins the batches in `k8-host-linked-batches.json`; `AutomationBatchK8Test` replays them on the host, checks the sweep against v1's
`removeSevereEffectsFromSource` predicate, the stale-save guard of a permanently vaulted card and the replaced-removal rule. The v1 host tests of
Resurrection, Reassurance and Rally drive v1's feature endpoint and are pinned to the v1 catalog (`V1_ENGINE_TESTS`); their live v2 counterparts
are `liveV2ResurrectionVaultsItsCardForGoodThroughTheBatch`, `liveV2ReassuranceRerollsAnotherPlayersRollAndRefusesItsOwnPlayers` and
`liveV2RallyGivesEveryCharacterWithASheetTheBardsDie`, and `liveV2ExclusiveEffectsMoveBetweenCharactersAndReachNpcTokens` runs Eye of the Storm's
sweep of an unstaged sheet and Wall Walk on an NPC token through the server. Additive: no wire shape changes (`OnlineProtocol.VERSION` and
`RemoteCompatibility.VERSION` unchanged).

### K9: Witch and linked leftovers

Task K9 converts the K rows and blockers left after K8 that four small reusable extensions express, with **primitives, not a registered
handler**: `Automation.zeroHopeClearArmor`, `EffectDef.requiresSourceEffect`, `ActionDef.benefitsPerAmount`, `Automation.lunarPhases` and
`witchAction` `lunarRoll`/`lunarAdvance`. Floor **935/994** (931 before K9, after G3x): Candescent Robes (Last Light Engine), Vital Ward, Conjured
Steeds and the Witch: Moon mastery (Lunar Phases) convert and are rewritten in the maintained catalogs.

**Extensions** (each in `schema.ts`, the JSON Schema, both validators where a constraint applies, and the shared conformance fixtures):
- *Watch trigger `given`* (an expression): the edge counts only when `given` also holds on both sheet states, before and after the change (a
  source absent from a state fails it), so the rule reacts to `condition` alone while `given` stays true (v1 `sameArmor`). Browser
  `watchRuns` and host `EffectLifecycle.watch` (`PassiveStatFold.watchGiven`) read it alike.
- *Literal track changes in host-applied watch rules* (`isLiteralTrackChange` in lifecycle.ts, `SourceAutomation.isLiteralTrackChange`): a
  `change` of the holder's `hp`, `stress` or `armor` marks (`mark`, `clear`, `set`) or Hope (`gain`, `clear`, `set`) by a literal whole
  amount, without `target` or `as`, keeps a watch rule host-applied; `EffectLifecycle.watch` applies it as an expiry consequence is applied
  (capped by the slots, never below 0). So a reaction to a state the host changes too (Hope spent in a batch or a host action) is never
  missed, and the browser runs none of it.
- *`Effect.requiresSourceEffect`* (a key, v1 `requiresSourceEffect` + `activationId`): the effect lasts while the character that applied
  it holds the effect instance it was offered with. When the host attaches an invitation it records the inviting character's current
  (last) instance of each key the offered claim rules' effects require on the report (`actionBenefits.sourceEffects {<key>: <instance
  id>}`, `LinkedGrants.recordSourceEffects`); without one the batch is refused, 409 "The source effect is no longer active." (v1 400). A
  claim batch's new effect that requires one is stamped with the recorded instance (`sourceEffectId`, `LinkedGrants.claimSourceEffects`),
  or refused, 409 "That circle has ended. Use the invitation from the current cast." when the inviting character no longer holds it.
  `LinkedGrants.reconcileSourceEffects` (in `normalizeDeathChanges`, after the linked grants, so on every saved change and batch) removes
  every v2 effect whose applier no longer holds that instance (an effect without a recorded instance: any effect of the key); an effect
  of a disabled applier is kept and an applier without a party sheet holds nothing, as v1's pass did (which now reads v1 instances only).
  The browser does not settle it (it holds no live copy of the applier). The batch accepts the field on an effect (`validateEffect`).
- *Expression-valued `invite.maxClaims`*: evaluated in the inviting run's scope when the run completes (`RuntimeResult.inviteMaxClaims`, a
  whole number from 0 to 100; 0 offers no claim). The report carries it (`invite.maxClaims` of `V2Report` and the batch's `reports[]`); the
  host takes the report's value only for a rule whose limit is an expression (400 when missing or out of range, or sent for a literal limit).
- *`effectState(key, state)`* (an optional number): the number state `state` of the first effect of `key` (a v1 effect by its name) the
  actor holds: its saved value (in a run, as the run staged it), else the literal `initial` of the effect's own unconditional passive
  `state` declaration; for a held v1 effect, its `counter.value` as `counter` (v1 Lunar Phases, until the one-time migration). Absent
  otherwise. The state ID is a literal. Browser `effectStateOf` (dispatch.ts) and the runtime; host `SheetQueries.effectStateOf`,
  `HostEvaluator`, `HostSubset`.

**v1 conversion.**
- `zeroHopeClearArmor: n` (armor only; 0 converts to nothing): a host-applied watch rule `zero-hope-clear-armor`, `enter` on
  `actor.tracks.hope.current == 0`, `given: equipped("armor", source.id)`, `change clear` of n Armor Slots. v1 (`ArmorFeatureRules`)
  cleared when the stored sheet with the same armor equipped had Hope above 0 and the saved one has 0; a first save, a new sheet and
  equipping the armor at 0 Hope clear nothing, as in v1.
- `requiresSourceEffect` on a chat benefit's effect (elsewhere v1 removed the effect on the next save: rejected) becomes
  `Effect.requiresSourceEffect`. A claimed copy is kept apart from the caster's own effect of the same key by G3x's per-caster
  claim keys (`claim:<actor>:<key>`), so the riders' steeds and the caster's own steed coexist, as in v1.
- `benefitsPerAmount` (only beside `chatBenefits` on a host-owned action with `selectAmount`, as v1's host reads it; `chatBenefitLimit`
  beside it is rejected): `invite.maxClaims: max(0, results.amount - 1)` (v1 `ArcanaSageRules.selectAmount`).
- `lunarPhases` (each face 1 to 6 once, one effect name; v1's own `group`, `counter` and `until` on a phase effect are rejected) with
  `witchAction: "lunarRoll" | "lunarAdvance"` (beside `id`, `label`, `description`, `texts`, `uses`, `usesSource` and `cost` only): the
  action's cost and uses, then `roll` 1d6 (lunarRoll), or `let (coalesce(effectState(<name>, "counter"), 0) % 6) + 1` after a leading
  `require hasEffect(<name>)` "Roll your Lunar Phases die first" (lunarAdvance), then a `branch` per face applying that face's phase effect
  with group `lunar-phases`, duration `session` and number state `counter` (the face, at most 6), and v1's line ("Lunar Phases: rolled 3.
  +2 to damage rolls."; `explicitReport`). The mastery's `effectCounters` names that effect.

**Differences from v1.** A claimed Vital Ward or steed ends with its cast on the host's next save of any party sheet (v1 the same); the
browser shows it until the host's copy arrives. Refusals answer 409 where v1 answered 400. The lunar die is rolled by the sheet (v1 rolled
it locally too).

**Not converted (named blockers, K9 re-checked).**
- `witchGrant` `talisman`/`lifeblood`/`runeWard`/`sprites`, `witchLinked` and `witchAction` `talisman`/`lifeblood` (Enchanted Talisman, the
  Witch: Hedge foundation; Lifeblood Talisman; Rune Ward; Forest Sprites; converted by Z1, see [Z1: Witch items and linked pools](#z1-witch-items-and-linked-pools)): two host mechanisms beyond these extensions. (1) An item-held
  linked grant: the host creates a unique inventory row (`witchTalisman`) that moves only by an inventory transfer, and whoever holds it
  receives the linked effect (proposed `linked.to: "itemHolder"` with a host-created item row). (2) A recipient pool binding: every
  recipient spends the caster's token pool (v1's `talisman-tokens:<caster>:<activation>` mirrors), which needs a resource of another
  character's source whose spends the host applies to the caster's live sheet in the spending batch or damage commit (409 on a stale count).
- `EffectDef.linkedTokenResource` (Invisibility): the same recipient pool binding, spent by the recipient's action roll option in its roll
  commit, with a `while` on that pool (converted by Z1).
- `splendorAction: "invigoration"` (Invigoration): a cross-actor use restore (proposed: a `restoreUse` step and batch operation lowering a
  spent use of another character, offered from that character's spent limited uses, which the host would add to the `linkedActors` copies,
  since the sheet holds no other character's usage; host stale-check 409) and its Hope dice, which v1's host rolls as a plain roll by the
  card's name (a `roll` or `requestChatRoll` step expresses them once the restore exists).
- `splendorAction: "zone"` (Zone of Protection): its `requiresSourceEffect` would convert, but the allies' mitigation reads the caster's
  host-kept Protection value (`protectionZone`, task L) and the entry also has `resetValue` (RD3).
- `overflowHope` (Reservoir Plate): the `armor.cleared {requested, cleared}` event (K5's proposal) must be produced by every Armor clear
  path; the browser paths live in `damage.ts`, `mitigation-v2.ts` (task L3) and `rest.ts` (task RD1), so it converts with them.

**Parity.** `k9-witch-linked.test.ts` checks the converted entries, runs Conjured Steeds' limit for each amount against v1's
`ArcanaSageRules` formula, and runs both lunar actions for every face against v1's `runActionDetailed` (the applied phase, its counter and
the report line; a held v1 phase is advanced through `effectState`). `K9HostTest` compares Last Light Engine's watch rule with v1's
`ArmorFeatureRules.normalize` over every armor slot, Hope and Armor state, the report's claim limit, `LinkedGrants` with v1's
`activationId` pass, and the host's storage of a lunar phase. The v1 host tests of Conjured Steeds and Vital Ward drive v1's feature
endpoint and are pinned to the v1 catalog (`V1_ENGINE_TESTS`); their live v2 counterparts are
`liveV2ConjuredSteedsLimitsClaimsAndEndsThemWithTheCast` and `liveV2VitalWardClaimsAreBoundToOneCircleAndExpireOnRecastOrSourceRemoval`.
Additive wire changes only (`actionBenefits.sourceEffects`, the report's `invite.maxClaims`); `OnlineProtocol.VERSION` and
`RemoteCompatibility.VERSION` are unchanged.

### Z1: Witch items and linked pools

Task Z1 converts the K rows K9 left with the item-held and recipient-pool blockers, with **primitives, not a registered handler**:
`witchGrant` `talisman`/`lifeblood`/`runeWard`/`sprites`, `witchAction` `talisman`/`lifeblood` and `EffectDef.linkedTokenResource`. Floor
**987/994** (982 before Z1, after Z4): the Witch: Hedge foundation (Enchanted Talisman), Lifeblood Talisman, Rune Ward, Forest Sprites and
Invisibility convert and are rewritten in the maintained catalogs.

**Extensions** (each in `schema.ts`, the JSON Schema, both validators where a constraint applies, and the shared conformance fixtures):
- *Item-held linked grant* `Effect.linked {to: "itemHolder", item: {name, note?, image?}, effect}` (an `item` only with `itemHolder`, code
  `context`): the host (`LinkedGrants.synchronize`) creates the item, a gear row of quantity 1 marked `linkedItem {sourceActorId, grantId}`,
  once per grant on the grant's holder (`linkedItemCreated` on the stored grant, so a stale save cannot create a second one); whoever holds the
  row has the copy of `effect` (stored as K2's copies, `linkedFrom`, reissued while it holds the item, as v1 did); the row is removed when the
  grant is no longer held, when its quantity is not 1 and when a second row of the same grant appears. It moves only by an inventory transfer:
  a sheet save that adds, removes or changes such a row's marker, name or quantity is refused (`LinkedGrants.validateSave`; fields the
  browser's normalizer adds on load are no change), a transfer to a disabled or non-player character is refused (the host reconciles the
  party only; a holder disabled later keeps the row until re-enabled), and the
  host's catalog hydration never takes it for a catalog item of its name. A disabled caster's row stays where it is. The batch accepts an
  `applyEffect` of an itemHolder grant only from an action rule of the run's own source that applies such a grant of that key (403 otherwise).
- *Binding of the applying character's pool* `bindPool {actor: "source", label?}`: in a held effect instance that names its applier
  (`sourceActorId`), the binding reaches that character's pool through the holder's host-kept mirror under the resources key
  `source:<applier>:<pool>` (`sourcePoolKey`; without an applier it binds the holder's own pool). Reads see the mirror (absent: 0); a change can
  only lower it (its capacity is its value). The host writes the mirror on every saved change and batch of the party
  (`LinkedGrants.mirrorSourcePools`, before the effect lifecycle and again after the linked grants): the applier's pool under the key its
  applying source keeps it at (`PassiveStatFold.sourcePool`, so a Copycat namespace applies; nothing stored reads the pool's declared
  initial value) while the applier still holds that source, a vaulted card included (v1's linked pools ignored a vaulted card; a vaulted
  Invisibility still ends, as v1's `InvisibilityEffects` zeroes its pool), else 0; a mirror no
  effect binds is removed, a disabled applier's mirror kept. Every drop of a mirror since the stored sheet is a spend the host applies to the
  applier's pool first (`settleSourcePools`; a rise is no spend and is written back; a spend the pool no longer holds is refused), whatever
  path saved it: a roll option's batch (whose `before` must equal the stored mirror: 409 when stale) or a sheet save after the damage dialog
  applied an option's cost. The batch accepts the key (`AutomationBatch.POOL_KEY`) when the run's source binds it with
  write access (`PassiveStatFold.poolWrite`). `label` names the pool in cost lines and blockers (`sourcePoolLabel`). A damage the host
  resolves (`MitigationRules.legacyOption`) spends it from the committed sheet's mirror, and the same commit's normalization takes it off
  the applier's pool.
- *Catalog conversion leaves out an action trigger's defaults*: `loadCatalogSources` (the rewrite, the on-load conversion, stored copies, the
  one-time migration) and `convertV1Catalog` write `compactAutomation` of the converter's output, an action trigger without `timing: "action"`
  and `visibility: "sheet"`, which every reader reads for an absent field. It keeps a DM testing character that holds every class and domain
  card within the host's sheet size limit (`OnlineSessionServer.MAX_SHEET_BYTES`, `testing.test.ts`); `convertV1Automation` is unchanged.

**v1 conversion.**
- `witchAction: "talisman"`: the action's cost and uses, then `requestAmount` of Hope from 1 to the Hope held ("Not enough Hope" below 1,
  v1's dialog and blocker), `spend` of it, `change set` of the source's pool `enchanted-talisman` (required) to it, the grant (a
  `witchGrant: "talisman"` effect, `replaceKey` as v1 removed the earlier grant by name) and v1's line "Spent N Hope to create an Enchanted
  Talisman with N tokens." (`explicitReport`). `witchAction: "lifeblood"`: the cost (an HP), the grant and "Created a Lifeblood Talisman. Give it
  from Loot to transfer its protection.". `bloodAutomation` is a no-op (G3e); other fields reject.
- `witchGrant` (in `LINKED_GRANTS`, v1's code-defined effects of `WitchEffects.linked`): `talisman`, `lifeblood` and `runeWard` link to the item
  holder with v1's item name, image and note; `sprites` to the party. The effects that spend v1's `talisman-tokens` mirror bind the kind's pool
  with `actor: "source"` (`enchanted-talisman`, `rune-ward`, `sprites`). A token-bound grant lasts while its kind's pool holds tokens, also when
  the definition names no `tokenResource` (Rune Ward's); `lifeblood` lasts while its holder has marked HP (`while: actor.tracks.hp.marked > 0`).
  Rune Ward's `destroyResourceOnMax` clears the bound pool (the damage resolution clears a source binding; any other change of one rejects).
- `linkedTokenResource: R` (only on an effect v1's host feature action applies): the effect binds R with `actor: "source"`, lasts while it holds a
  token, and its one roll option `spend-token` (roll `action`, no cost or uses of its own: v1 `spendSelected` reads that ID) spends one. The cast
  trigger (id `cast`, with a target, as v1 `isCast`) reports "Prepared N <label> on the caster's card." and sets R to the Spellcast total (v1
  `prepareCast`) after the target is chosen.

**Differences from v1.** The talisman effect's text no longer names the creator's actor ID, and the holder's effect lists no token count of its own
(v1 declared the mirror as a resource of the copy); the damage dialog and roll options name and check the mirrored tokens. A mirror that rose in a save is written back instead of
refusing the save. The Invisibility token is spent by the batch the recipient's roll commits after it is posted (no host round trip before the
roll, user decision); v1 spent it in the roll's transaction. v1's roll transaction leaves a v2 option's `spend-token` tag alone
(`InvisibilityEffects.spendSelected`). A self-cast Invisibility in Online Play reads the caster's own mirror like any recipient.

**Parity.** `z1-witch-linked.test.ts` runs each converted entry against v1: the talisman action (amounts, pool, grant, report, blocker), the
Lifeblood cast and recast, the holder's mitigations on v2 copies with mirrors beside v1's linked effects with `talisman-tokens` mirrors
(`computeDamage`/`applyDamage`: HP marked, costs, the pool after, Rune Ward's 8), the sprites' attack option and the Invisibility cast and token
spend, and pins the batches in `z1-witch-linked.json`. `Z1HostTest` replays them on the host with `normalizeDeathChanges`' passes: the item
against v1's `WitchEffects` item, its transfer, spends, a refused stale or overspent mirror, the grant's end with the last token or HP, the
Invisibility pool against v1's `prepareCast`, and the save check. The v1 host tests of Lifeblood Talisman and Invisibility drive v1's feature
endpoint and roll transaction and are pinned to the v1 catalog (`V1_ENGINE_TESTS`); their live v2 counterparts are
`liveV2LifebloodTalismanPaysHpAndARecastReplacesItsItem` and `liveV2InvisibilityTokensAreSpentByTheRecipientsBatch` (both also save the hydrated
sheet back). Additive wire changes only (the mirror pool key, the item marker); `OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION` are
unchanged.

### Incoming damage and mitigation (L1)

**Pilot (task L1), the interface L2a–L2c build on.** Damage resolution stays code-owned: the incoming-damage dialog
(`computeDamage`/`applyDamage` in `web/src/daggerheart/damage.ts`) resolves the damage in v1's fixed stages. A v2 source's
mitigation options are its `damage.before` event rules; the resolution reads each rule's steps as **declarations** at the stage
v1 reads the matching v1 field, so a converted option goes through exactly the arithmetic of its v1 original. Nothing runs the
rule through `runRule`, and nothing about it reaches the host before the damage is applied (the dialog commits as v1 does, below).
Floor 817 (783 before L1, after K2): the 34 entries whose only open fields were these mitigation options now convert and ship as v2.

**The rule.** `{id, label, description?, texts?, condition?, trigger: {type: "event", event: "damage.before", activation?,
defaultOn?}, steps}`. `activation: "optional"` is a row the player ticks (`defaultOn` ticks it when the dialog opens);
`automatic` (the default) and `required` apply whenever the option's conditions hold, as v1's `passive`. The dialog lists every
v2 source's rules in rule order at the source's place in v1's source order (equipped armor, weapons, features and heritage,
loadout cards and their spells, the borrowed card, items with quantity, effects), beside v1 sources. `label` and `texts`
(`name`, `option`, `button`) show the row as v1 shows an option. The rule's `condition` is read when the dialog opens, before the
damage is known (it may read the character and its effects; `event.damage` is then zero and physical): a false condition hides
the row, as v1 hides an option whose `requiresEffect` is not active.

**`event.damage`** is `{amount, severity, markedHp, type}` (the `damage.before`/`damage.after` scope): `amount` is the damage
entered, `type` `physical` or `magic`; `severity` is 0; `markedHp` is the HP the damage marks before replacements (v1
`hpBeforeReplace`) while costs are evaluated and 0 elsewhere.

**Steps, in the order the resolution reads them:**

| Step | Stage and meaning (v1 field) |
|---|---|
| `use {counter}` | Availability, before the damage is computed: an exhausted counter blocks the row with v1's "No uses left …"; each applied option spends one use (v1 `uses`; `source` is the source's own counter). Uses are saved in the source's v2 state, not the sheet's `usage`. |
| `require {when, unavailable}` | Availability: false shows `unavailable` (`{source}` is the source's name) as the row's blocker (v1 `when.type`, `hpUnmarkedMax`, `armorFull`, `min` with v1's messages). It sees `event.damage.type` and `amount`. |
| `spend {resource, amount}` | Costs, paid when the damage is applied, summed with every other option's and checked as v1 checks them ("Not enough Hope", "Not enough <pool label>"…). `event.damage.markedHp` is v1's `@hp`. A pool no active source defines blocks the row ("Resource unavailable: <id>"). |
| `damageGate {gate}` | Stage conditions the resolution checks where v1 checks them (option inactive with v1's reason otherwise): `severity` (with `severity: [minor…massive]`, the incoming severity after damage reductions; such an option takes no part in the damage reductions, v1 `when.severity`), `armorMarked` (`when.armor`), `lastArmor`, `lastHp`, `markingHp`, `minMarkedHp` (with `amount`), `avoidsAll`, `finalSevere`, `noArmorSlot` (v1 `insteadOfArmor`). |
| `adjustDamage {operation, amount?}` | The arithmetic: `double`, `halve`, `reduce` (damage reductions; resistance never stacks), `thresholds`, `negate`, `blockArmor` (`armorBlocked`), `armorSlots`/`anyArmorSlots`, `armorSeverity`, `saveArmor`, `severity`, `hp` (before the HP cap), `markedHp` (after it, v1 `markedHpOnly`), `replaceHp`, and `armorCost {resource, amount}` (charged per Armor Slot the damage marks). A rule declares each adjustment, gate or HP change at most once (a visible problem otherwise). |

Since L2a the resolution also reads `damageDice` and applies the consequence steps of
[Stored rolls and effect-coupled mitigation (L2a)](#stored-rolls-and-effect-coupled-mitigation-l2a); any other step type (or one of
those it cannot apply) makes the option's row show the problem instead of being skipped. Amounts may be expressions (source scope plus `event`); a value that cannot be evaluated makes the option inactive with the
problem, and a v2 source the sheet cannot run (no instance ID, invalid automation or state) still lists one row whose blocker says
so. Neither is silently dropped.

**Interface.**

- Browser: `web/src/daggerheart/mitigation-v2.ts` (`v2Scope`, `v2SourceMitigations`, `v2Option`, `v2Costs`, `v2Uses`,
  `v2Blocker`, `spendV2Use`, `v2PoolLabel`) feeds `AvailableMitigation.v2`; `computeDamage` re-reads a v2 option against the
  damage (`v2Option`) and its costs against `markedHp` (`v2Costs`), `damageBlocker` counts v2 uses per counter, `applyDamage` spends
  them in the source's saved state (`automationState`), and `mitigationCostText` names v2-only pools by their declared label. The
  runtime's synchronous `ruleValue` and `counterUses` (runtime.ts) evaluate a rule value and read a counter for such
  declaration readers. The applied damage is saved like any other local sheet change (v1's path): no batch, no host round trip.
- Host: the incoming-damage request the dialog sends for options v1's host settles itself (`resolveBoneValorDamage`: Fear, Rise Up,
  Unyielding Armor, Zone of Protection) names every applied option `{key, id}`; for a v2 source the `id` is the rule ID, and the host
  reads the rule through the P4 accessor (`SourceAutomation`, validated) as v1's option shape (`MitigationRules.legacyOption`:
  `passive`, the `when` gates, `cost`, `armorCost`, `finalSevere`, `insteadOfArmor`), so the same host code applies both. Its cost
  amounts must be whole numbers or `event.damage.markedHp` (v1's host reads no other value there either; another value is refused
  with "This mitigation uses a value the host cannot apply."). v2 uses are not counted on the host (the saved sheet carries the
  source's counter, as v1's sheet carries `usage`; cheating is out of scope).

**v1 conversion.** `Automation.mitigation` then `conditionalMitigation` (one list in v1's dialog) become one rule
`mitigation-<id>` each, in order (IDs must be unique across both lists; the own use counter is `mitigation-<id>`, the ID the state
migration maps `<key>:mitigation:<id>` to). Steps are emitted in v1's blocker order: `use`, the `require` gates, the `spend` costs,
the `damageGate` stage gates, the `adjustDamage` operations. `@hp` becomes `event.damage.markedHp`, `@armorScore` (any case)
`actor.stats.armorScore`, other `@values` as everywhere. Lossless no-ops: `defaultOn` on a passive option, an empty `when.severity`,
`minMarkedHp: 0`, `markedHpOnly` without `hp`, `uses: "source"` on a source without uses. Rejected: a repeated option ID
(`v1-ambiguous`), mitigation in an attachment's automation (`attach.automation`, which v1 merges into the gear: `v1-attached-mitigation` since L2a, owner L), and
every field L2 owns (`v1-unsupported`).

**Parity.** `l1-mitigation.test.ts` resolves every converting field and every converting catalog option through v1's real
`computeDamage`/`applyDamage` and through its converted rule over randomized damage, sheets and selections (arithmetic, thresholds,
Armor Slot use, costs, uses, blockers, order, report); `damage-view.test.ts` compares the dialog's rows and applied report;
`OnlineSessionServerTest.boneValorIncomingDamageReadsV2MitigationRulesLikeTheirV1Options` the host path.

**For L2a–L2c (not delivered by L1).** Consequences of an applied option (`effect`, `endEffect`, `endEffectIfNoHp`, `report`,
`gainHope`, `clearStress`, `giveFear`, stored rolls and damage, `followUp`…) extend this rule with ordinary steps (`applyEffect`,
`removeEffect`, `change`, `changeFear`, `report`, …) that `applyDamage` applies after the damage, and dice (`roll`, `MitigationRoll`)
a declared pool the resolution rolls at its stage; each needs its host reading added to `MitigationRules.legacyOption` where v1's
host reads it. Effect preservation (`preserveEffect`, `preserveAfterIncomingDamage`, v1 `hpMaintenance`): an effect's own mitigation
rule carries `presentation.optionId`; `applyDamage` passes the applied options' tags (`option:effect:<instance id>:<option>`) as
`rollTags` to its `damage.after`/`hp.marked` `endEffects` calls, and the effect's end names the option in `unlessOption`
([Effect lifecycle](#effect-lifecycle-g3a)). `EffectDef.mitigation` (an effect's options, e.g. Last Bastion) becomes the effect's own
`damage.before` rules, which `availableMitigations` already reads from a v2 effect instance's `automation`.

**Differences from v1.** None in resolution or report. A row whose v2 source cannot run is listed with its problem (v1 had no such
state). Legacy equipment rows that are not linked to the catalog no longer receive missing mitigation metadata from a converted catalog
entry (the R1 rule for every v2 entry: a v2 block is never merged into a v1 row).

### Stored rolls and effect-coupled mitigation (L2a)

Built on L1's declarations: the resolution still reads a `damage.before` rule's steps itself, nothing runs it through `runRule`,
and nothing reaches the host before the damage is applied. Floor 833 (823 before L2a, after J3 and J4): Galapa, Harrowbone Armor,
Circle-Forged Dreadplate, Resonant Harness, Primal Origin's mastery, Syndicate's mastery, Shrug It Off, Lightning Scarab,
Witherroot Charm and the Werewolf convert; Resonant Harness and Witherroot Charm stay v1 with the other rest/downtime entries
until RD1 (`HOLD_BACK_RULES`), the other eight ship as v2.

**Dice.** `damageDice {dice, success?, each?, as?}` (only in a `damage.before` rule, once per rule; `each` requires `success`) is
v1's `MitigationRoll`: the resolution rolls the dice where v1 rolls them (`computeDamage` `hits`, one `1dS` per die, kept per option
in the dialog's dice and shown as v1 shows them). Without `success` their total is a damage reduction beside the `reduce`
adjustments; with it each die at or above `success` is a hit, and the rule's `severity`, `hp`/`markedHp` and `saveArmor` amounts
are multiplied by the hits (`each`) or by 1 when any die hits. `dice.count` is read at the stage with `event.damage.markedHp` set to
the HP that stage counts (v1 `count: "hp"`: the final severity for `hp`, the capped HP for `markedHp`, 0 in the reductions). A
bonus is not read (a visible problem). `as` binds the dice the resolution counted (a roll value; no dice when it rolled none) for
the consequences (no converted v1 field uses it yet; `storeRoll` will).

**Consequences**, applied by `applyDamage` after the damage where v1 applied the option's `effect` (`applyV2Consequences` in
`mitigation-v2.ts`), in step order; each later step sees the sheet as the earlier ones left it. `event.damage` is then the resolved
damage: `amount` the damage entered, `severity` the final severity (0 when negated), `markedHp` v1's `@hp`, and `type`.

| Step | Applied as |
|---|---|
| `applyEffect {effect}` (no `target`) | The stored instance `AutomationBatch.apply` builds (the definition without `duration`/`bindings`, `id`, `until`, `source` = the source's name, `sourceKey`, `params` from the bindings, whose placeholders fill the text), after removing what its `group` and `stacking` replace (DM-managed and permanent effects stay); no applying actor ID, as v1's local `addEffect`. |
| `removeEffect {key, fromSource?}` (no `target`) | Removes the character's non-DM-managed, non-permanent effects with that key (a v1 effect by name). |
| `change {resource: {resource}, operation: "gain", amount}` | Adds a whole, nonnegative amount to a character pool the source declares (`pool`) without a maximum; any other pool is a problem. |
| `roll {dice, as}` | Rolls with the dialog's dice and binds the roll value. |
| `report {text, values}` | A damage-report line, formatted as the `report` step formats it (results of earlier `damageDice`/`roll` steps in scope). |

Before the Apply button is enabled, the dialog applies the consequences of the selected options to a copy of the sheet; a value
that cannot be evaluated is the dialog's error, so a failing consequence never applies half of a damage. The runtime helpers are
`ruleValue` (now with `results`), `ruleBindings`, `ruleReport` and `plainRoll` (runtime.ts).

**v1 conversion** (`mitigation` in convert-v1.ts):

| v1 field | v2 |
|---|---|
| `requiresEffect: name` | rule `condition` `hasEffect("name")` (the row is hidden, as v1 lists the option only while it is active) and a `require` with v1's "Required effect is no longer active" after an `excludesEffect` require, for an effect that ended after the rows were listed |
| `excludesEffect: name` | a leading `require !hasEffect("name")` with "Effect is already active" |
| `roll {count?, sides, success?, each?}` | `damageDice` after the stage gates: `count` "hp" → `event.damage.markedHp`, "quantity" → 1 (an option without `quantity`, which v1 counts once; `quantity` itself is L2b's), `@hp` → 0 (v1 reads no HP there), absent → 1, other values as L1 amounts; `each` without `success` is inert |
| `effect` | `applyEffect` of the converted effect (stacking `replaceKey`, v1 `addEffect`); an effect with `die` is rejected (`v1-unsupported`: its rules would read the application-time `params`, see below) |
| `storeDamage: pool` | `change gain event.damage.amount` and the line "<label>: stored {stored} damage ({total} total)." The pool must be declared by the same automation without `max` (v1 never clamps it; `v1-unsupported` otherwise) |
| `endEffect: name` | `removeEffect` of that key, after the stored values |
| `followUp {dice, text}` | `roll {dice, as: "followUp"}` and the line "<label>: rolled {total} (<text>)", last |

**Not delivered by L2a** (inventory rows still owned by L, each with its proposal): `endEffectIfNoHp` (v1 ends the effect only when
this option alone keeps every HP unmarked, a counterfactual resolution; proposed: a consequence-scope field such as
`event.damage.markedHpWithout` read by a `branch` around `removeEffect`), `preserveEffect` and `preserveAfterIncomingDamage` (every
user is an effect's own option, `EffectDef.mitigation`, rejected until L2c; proposed: `unlessOption` extended to the effect's
`damage.before` rules, `applyDamage` passing the applied options' tags as `rollTags`, and damage gates with v1's "the effect is
already maintained" blockers; an option naming another source's effect needs a cross-source lifecycle binding), `storeRoll`
(Sparkleweave's Capacitor) and `storeHalvedDamage` (Claws of Yifang). `storeRoll` maps onto delivered primitives: `damageDice`
with `as: "dice"`, `applyEffect` with `bindings {stored: results.dice.total}` (the text ending " Stored: +{stored}."), the effect's
`stored` roll option adding `params.stored`, and v1's report line. But a held effect instance's automation is validated without
`params` (`validationProblem` in dispatch.ts, the host's `SourceAutomation.validate`), so that option rule would make the instance
an invalid source; proposed: validate an effect instance's automation with `params` typed from its saved `params`, in the browser
and on the host, with conformance fixtures (the same gap rejects a mitigation `effect` with `die`). `storeHalvedDamage` also adds to
the stored value of an effect of that name already held, which no expression reads; proposed in addition: an
`effectParam(key, name, default)` expression in the browser, the host evaluator and the evaluation conformance fixtures.

**Host.** v1's host reads none of these fields (its incoming-damage path settles Fear, Rise Up, Unyielding Armor and Zone of
Protection only), so `MitigationRules.legacyOption` ignores the new steps and returns the same option shape;
`MitigationRulesTest` pins that. The browser's applied sheet, effects included, is what the host stores, as for v1.

**Parity.** `l2a-mitigation.test.ts` resolves every converting field and every converting catalog option through v1's
`computeDamage`/`applyDamage` and through the converted rule over randomized damage, sheets, held effects, dice and selections:
arithmetic, the dice kept and shown, blockers, costs, applied, stored and ended effects (name, kind, duration, text, source, stored
value), pools, derived stats and the report.

**Differences from v1.** An ended effect (`endEffect` → `removeEffect`) keeps DM-managed and permanent effects of that name,
where v1 removed every effect of the name. This is required, not only consistent with G3e: the damage is saved as a player sheet
save, which the host refuses when it removes a DM-managed effect (`DmEffectProtection`, K6: "Only the DM can remove this effect."),
so v1's removal made the whole damage save fail; a permanent effect is removed only in sheet edit mode (I5).
`l2a-mitigation.test.ts` pins it. A follow-up of several dice rolls one die at a time (same distribution). The applied effect is a
v2 instance (`key`, `sourceKey`, `params`). Ordering: the consequences run as one block where v1 applied the option's `effect`, in
step order, which the converter emits in v1's field order (effect, stored damage, ended effect, follow-up); v1's per-option use
count and item consumption, which fall between them in v1, add no report line, so the report and sheet are the same. The L2b
fields v1 applies before `effect` (tokens, Stress, Patron Dice...) precede it as steps of the same block; see
[Remaining mitigation options (L2b)](#remaining-mitigation-options-l2b).

**Host claims of converted roll triggers.** The Werewolf now ships as v2: Wolf Form's "mark Stress" trigger is the after-roll rule
`trigger-hope-stress`, claimed through the G1/G2b batch (`OnlineSessionServerTest.liveV2WolfFormClaimsItsStressTriggerOncePerRoll`:
Stress paid once, a duplicate refused). Its condition (Wolf Form held, Hope or critical) is checked where the chat button is
offered (`transformations.test.ts`, against v1's `availableRollTriggers`); by the user's decision the host does not re-check v2
after-roll conditions, so a claim without Wolf Form or on Fear is not refused by the host as v1's host did. The v1 host test stays
pinned to the v1 catalogs (`V1_ENGINE_TESTS`).

### Companion lifecycle (J2)

Task J2 owns the `companion-lifecycle` rows (Beastbound's companion). Like J0 and K2 it uses **declarations and primitives, not a
registered handler**: the companion lifecycle stays code-owned (web `companion.ts`, host `CompanionDeclarations`), and a source
configures it with data the code reads instead of v1 `automation.companion`. Floor 836 after J2 (833 before J2, after L2a): the three
Beastbound subclass entries (foundation, specialization, mastery) convert and ship as v2.

- **`companion {evasion, stress, maxStress, damage, range, dice, ranges, options}`** declares the companion: base Evasion, Stress
  slots and maximum, starting damage die and range, the damage-die and range ladders (1-32 distinct steps each) and up to 64 training
  options `{id, name, text, max, choose?, stat?, value?, armored?, rescue?, automation?}`. Directly in an unconditional passive rule,
  at most one per source (code `context`, `duplicate`). The first sheet feature declaring a companion (v1 or v2) is the
  character's companion source (`companionRules`). The saved companion stays the sheet's `companion` record (name, animal, attack,
  Experiences, training picks, Stress, unavailable): J0's entity stats are numbers only, so the record is not moved into
  `entities`. Option behaviour: `choose: "experience"` (+1 to an Experience), `choose: "attack"` (one damage-die or range step),
  `stat` with `value` (they go together, code `value`): `stress` adds Stress slots up to `maxStress` and `evasion` adds Evasion when
  trained, `hope` gives the owner `value` extra Hope slots while trained (an option counts once however often it was picked);
  `armored: true` lets an owner Armor Slot replace companion Stress (the companion page's damage dialog, `companionIntercept.armored`);
  `rescue: true` is the last-HP rescue (roll a d6 per unmarked companion Stress slot, mark them; any 6 clears the last HP). The
  reports name the trained option (`<name>: marked one owner Armor Slot instead of companion Stress.`, `<name>: <companion> rolls ...`).
  `automation` is a v2 block validated in place as a source of its own (category classes): while the option is trained it runs as
  the source `<owner instance>/training:<id>` (kind `training`), as v1's trained options did.
- **`companionTraining {count}`** (1-100) declares extra training picks when the source is acquired (v1 `companionTraining`), at
  most one per source, in the same place.
- **`companionAvailable()`** is true while the character has companion rules, a companion that is not unavailable and an unmarked
  companion Stress slot (v1 `companionAvailable`); **`companionTraining(id)`** is how many saved training picks have the option ID
  (0 without companion rules). Both are sheet queries (`CharacterQueries`, host `SheetQueries`) in the host evaluation subset.
- **The `companionStress` track** (`{track: "companionStress"}`, `actor.tracks.companionStress`) is the companion's Stress (marked =
  `companion.stress.on`, max = its slots). It exists only while companion rules are declared and the companion exists; reading or
  changing it otherwise fails (`reference`, the host batch refuses "This character has no companion."). The G1 batch applies it to
  the sheet's `companion.stress.on`; marking the last slot sets `unavailable`, as v1's `syncCompanion`.
- **`companionIntercept {armored?}`** (a `damage.before` rule only, at most one per rule) makes an L1 mitigation option the
  companion taking the hit: the dialog lets one intercept be selected at a time, and on apply the companion marks one Stress
  (`markCompanionDamage`); with `armored` the option's own cost marks the owner's Armor Slot instead and the report names the trained
  Armored option and the source. Its availability checks are ordinary `require` steps before the option's `use`.

**v1 conversion.** `Automation.companion` → `companion` (rule `companion`). v1 gave three options their behaviour by ID; they
convert to declared capabilities: `light-in-the-dark` → `stat: "hope", value: 1` (v1 adds one Hope slot whatever its value; another
`stat` or `value` beside it rejects, `v1-ambiguous`), `armored` → `armored: true`, `bonded` → `rescue: true`. A `hope` stat on any
other option (v1 ignores it), a `value` without `stat`, repeated option IDs and repeated ladder steps reject; `stat: "stress"`
without value converts to 1 and `evasion` to 0 (v1's defaults). `companionTraining: N` → `companionTraining {count: N}` (0 converts
to nothing). `requiresCompanion` → a leading `require {when: companionAvailable(), unavailable: "Your companion is unavailable"}`
(rank after the Hope minimum, before the Druid aura: v1's `actionBlocker`) on actions, roll options and triggers; on an effect,
`while: companionAvailable()` (v1 `syncEffectDependencies`). `ActionDef.companion` on a sheet action → the same blocker, then after
the cost and uses (v1 `runAction`) `comfortHope` → `change gain hope 1` ("gained N Hope") and `comfortStress` → `change clear stress
1` and `change clear companionStress 1` with v1's one line "cleared N owner Stress and M companion Stress" (`explicitReport`; fields
whose lines v1 reports after it reject beside it). On a roll option or trigger it rejects (v1 runs it there through
`commitRollOptions` and the local chat card but not its host path; no catalog user). Roll target `companion` → `source:companion`;
a roll trigger on it also gets the condition `companionAvailable()` (v1 `triggerApplies`). `MitigationOption.companionIntercept` →
`require companionAvailable()` and, with `companionArmored`, `require companionTraining("armored") > 0` ("Your companion has not learned
Armored"; v1 reads the option ID), both before the `use` (v1's blocker order), and a final `companionIntercept {armored?}`.

**Host reads** (criterion 7): every host reader of v1 `automation.companion` reads either version through `CompanionDeclarations`:
`BrowserStatRules`/`PassiveStatFold` (trained options in `activeFeatures` and as sources), `SheetQueries` (`hasFeature`), `ChatCards`
(the shared companion weapon), `OnlineSessionServer` (a v1 trigger's `weaponRange` on a companion attack, through the P4 accessor) and
`BoneValorRules.validateDamage` (the rescue capability; v1 rules keep the `bonded` ID). `HostActor` carries `companionStress`.

**Parity.** `j2-companion-parity.test.ts` runs v1's code on the v1 Beastbound sheet and the same code or the v2 runtime on the
converted sheet: rules and capabilities, training, entitlements, Hope slots, the companion weapon, damage and Armored, the rescue, Loyal
Friend's options (blockers, arithmetic, report, tracks, the shared use), its action, Creature Comfort (blockers, changes, report) and
the Build on companion success trigger. It pins the Creature Comfort batches (`j2-companion-batches.json`), which
`CompanionLifecycleJ2Test` replays on the host with v1's results, beside the host readers' v1/v2 parity. Reuse fixture: "Familiar"
(other statistics, ladders and option IDs: `sparkle` two Hope slots, `plated` armored, `devoted` rescue, a trained option with its own
action) with a "Familiar Bond" that grants training and intercepts.

**Differences from v1.** None in mechanics or reports for the maintained entries. A v2 option's `stat: "hope"` adds `value` slots
(v1 always one, and only for its ID). An `effect` requiring the companion also ends on the host (v1's host did not read the field).
`OnlineSessionServer`'s weapon-range read of a v2 companion skips a source whose v2 automation is invalid. The v1 companion page,
creation and level-up code was retired in task M.
### Remaining mitigation options (L2b)

Built on L1's declarations and L2a's consequences: the damage resolution still reads a `damage.before` rule's steps itself, nothing
runs it through `runRule`, and nothing reaches the host before the damage is applied (the Fear, Stress and hidden roll the host
settles are read from the committed request, as in v1). Floor 875 (851 before L2b, after I8): 24 entries convert (the Resonant Aegis,
Prismhide, Briarforged, Ruinwake, Brightnerv, Gravefaith, Banded (four tiers) and Godbound armors, Summoner Necromancy's mastery,
Juggernaut's mastery and specialization, the Pact of the Wrathful foundation, Mirror of Marigold, Dark Army, Never Upstaged, Octarine
Brace, Rise Up, Spellcharge, Splendor-Touched, Thorn Skin and Unyielding Armor); the Necromancy mastery stays v1 with the other
Summoner subclass entries (`HELD_BACK`: it binds the circle pools only the v1 `summoner` entry shares), the other 23 ship as v2.

**Dialog controls** (inline controls, which must precede every other step of the rule; the incoming-damage dialog renders them as
the roll dialog renders those of a before-roll rule, and the validators now accept `inline` in a `damage.before` rule too):

| Step | Meaning (v1 field) |
|---|---|
| `requestAmount {prompt, min: 1, max, as, inline, costSuffix?}` | `quantity`: the player picks 1 to `max` uses (also capped by what the costs allow). The rule's costs (`spend`) and reductions scale with the amount, the host multiplies the costs, and a dice count reads it as `results.<as>` (v1 `roll.count: "quantity"`); the converter emits `prompt` "How many to spend", `max` 20, `costSuffix` " each". |
| `choose {prompt, options, min: 1, max: 1, as, inline: {default?, ariaLabel?}}` | `recoveryChoice`: a select offering the options, defaulted by `inline.default` (a string expression read when the dialog opens). One selection (`DamageInput.recovery`, which the host also reads) serves every applied rule that offers one, as in v1; the consequences read `results.<as>` (a one-item list). |

**Declarations** the resolution reads at v1's stages:

| Step | v1 field and stage |
|---|---|
| `damageGate marksHp` | The option is dropped (v1's "Requires marking at least one HP") when the damage marks no HP after replacements. v1 drops `clearStress` and Patron Dice options so, and the converter emits it for both; it differs from `markingHp`, which reads the HP before replacements. |
| `adjustDamage markStress {amount}` | `markStress`: Stress marked with the damage, paid with the costs; Stress that cannot be marked marks HP instead (Bulky). 0 or less is no-op, as in v1. |
| `damageDice {hidden}`, `{post}` | `hiddenRoll`: the dialog shows no faces and the host rolls the dice when the damage commits. Only the roll the host hard-codes converts (Proficiency d6, success 6, `saveArmor` 1; `v1-unsupported` otherwise). `reportRoll`: after the damage the dialog posts the counted dice's total to the chat (a rule without dice is `v1-unsupported`, v1 posts a total of 0). |
| `changeFear {operation: gain, amount}` | `giveFear`: the browser only declares it; the dialog commits through the host, which grants the Fear with the damage (and reports it, as for v1). |
| `consumeItem {amount: 1}` | `consumeItem`: the row is blocked with "None left" without an item with quantity (at v1's place after the uses), and one item is removed when the damage is applied. Only an inventory source (`items`, `consumables`) converts; v1 never offers the option of another source. |
| `require` with `loadoutCount(domain) >= min` | `loadoutDomain`: v1's first blocker, "Requires more matching domain cards in the active loadout". |

**Consequences** applied by `applyDamage` after the damage, in step order (the L2a block), now also: `change` of the Hope track
(`gain`, capped at the Hope slots) or the Stress track (`clear`, at most the marked Stress), or of a character pool the source
declares (`gain` clamped by its `max` as v1 clamped gained tokens, `clear`, `amount: "all"` allowed for a clear); `as` binds the
amount that changed. `branch` (a `then`/`else` of consequences), `forEach` that only collects values (no body steps, `as` required)
and the `damageDice` binding (`as`, with `contains(results.<as>.faces, n)`). `event.damage.markedHp` is now the HP the damage marks
**after replacements** in the consequence scope (v1's `hp`, as the `damage.after` event reads it; L2a documented v1's `@hp`,
which no consequence read). In reports, `{source}` is the name of the rule's source unless the step gives a value of that name
(validators and runtime). A `report`, `change` or `roll` step the resolution cannot apply is still the option's problem.

**v1 conversion** (`mitigation` in convert-v1.ts), in v1's order (the controls first, then `loadoutDomain`, `excludesEffect`,
`requiresEffect`, the use limit, `consumeItem`, the damage conditions and costs, the stage gates including `marksHp`, the dice with
their flags, the adjustments including `markStress`, `changeFear`, then the consequences):

| v1 field | v2 |
|---|---|
| `destroyResourceOnMax: pool` | a `branch` on `contains(results.dice.faces, <sides>)` (the `damageDice` binds `dice`) around `change clear all` and v1's line "<label>: maximum Ward Die result; the trinket is destroyed after reducing this damage."; nothing without a roll (v1 never fires). The pool must be one of the automation's own resources without a group (`v1-unsupported` otherwise). |
| `gainTokens {resource, perHp?, amount?}` | a `branch` on `event.damage.markedHp > 0` around `change gain` (`amount`, else `markedHp * perHp`) and "{source}: gained {tokens} <pool label>."; whole amounts from 0 to 1000, the same pool rule. |
| `clearStress: n` | the `marksHp` gate, `change clear` of the Stress track and "{source}: cleared {cleared} Stress."; the host reads `clearStress`. 0 is no-op. |
| `patronDice: "vengeance"` | the `marksHp` gate, a `roll` of `event.damage.markedHp` dice (a d8 from level 5), two collect-only `forEach` steps (the faces, the 4+ results) and v1's line "Deadly Vengeance: rolled ...". |
| `reflectHp` | v1's line "Eye for an Eye: the adversary within Melee range marks {hp} HP." |
| `recoveryChoice` | the `choose` control (default Hope unless the Hope track is full) and a `branch` clearing 1 Stress ("Not Done Yet: cleared {amount} Stress.") or gaining 1 Hope ("Not Done Yet: gained {amount} Hope."). |
| `gainHope: n` | `change gain` of Hope and "<label>: gained {gained} Hope."; the host reads `gainHope`. |
| `report` | a `report` step "<label>: <text>" (nothing for an empty text). |
| `giveFear`, `markStress`, `hiddenRoll`, `reportRoll`, `quantity`, `consumeItem`, `loadoutDomain` | as the tables above. 0 amounts are no-ops; negative or fractional ones are `v1-bounds`. |
| `protectionZone` | **Open, `v1-unsupported`**: v1 advances the shared Zone of Protection value of every ally on the host, and only host-generated effects carry it (no catalog source does). No damage declaration for a shared zone is defined; proposed: it converts with the zone entity handler (K1/L2c, an entity pool the host advances), not as a mitigation step. |

**Host.** `MitigationRules.legacyOption` reads, besides L1's fields, what v1's `resolveBoneValorDamage` settles itself: `quantity`
(`requestAmount`), `giveFear` (`changeFear gain`), `clearStress` and `gainHope` (a top-level `change` of the Stress track clearing
or the Hope track gaining a whole number), `markStress`, `recoveryChoice` (`choose`; the Hope and Stress changes inside its
branches are the field's) and `hiddenRoll` (`damageDice hidden`). A `change` of Hope or Stress it cannot mirror (an expression
amount, another operation, one inside a branch of a rule without `choose`) or a Fear it cannot grant is refused with "This
mitigation uses a value the host cannot apply.", since the host recomputes Stress and Hope and would drop it silently. The dialog
commits through the host when an applied option gives Fear, hides its roll or clears Stress. The host also refuses a shape it
cannot mirror instead of resolving it wrongly: hidden dice other than Proficiency d6 with success 6 beside `saveArmor 1`, a
`choose` whose options are not `hope` and `stress` or whose branches change Hope or Stress by other than 1, and a Stress clear
without the `marksHp` gate (the host clears Stress only when HP is marked).

A companion's attack is a weapon of a posted roll (`event.roll.weaponName`/`weaponRange`) only while the companion is available, as
v1's `criticalMeleeBonus` reads it, so Pummeljoy's critical Melee reward on a companion attack matches v1
(`l2b-companion-melee.test.ts`: available Melee, unavailable and out of range). The host does not re-check a v2 claim's condition.

**Parity.** `l2b-mitigation.test.ts` resolves every converting field (in combinations v1 resolves in different stages, with random
pools, quantities, recovery choices, items and loadouts) and every converting catalog option through v1's `computeDamage`/`applyDamage`
and through the converted rule: the arithmetic, dice, blockers, costs, pools, Hope, Stress, items and the report must match;
`damage-view-l2b.test.ts` compares the dialog (quantity, recovery, host commit, posted roll); `MitigationRulesTest` and
`OnlineSessionServerTest.boneValorIncomingDamageReadsV2L2bFieldsLikeTheirV1Options` the host.

**Differences from v1.** None in resolution or report. The v1 `/api/roll-reward` claim tests of Pummeljoy (now v2 through the
Juggernaut mastery) moved to the v1 catalogs (`V1_ENGINE_TESTS`), and `liveV2PummeljoyJoinsTheSingleClaimLikeV1` covers the live v2
claim.

### Entry-level mitigation and dice pools (L2c)

Built on L1's declarations and L2a/L2b's consequences: the damage resolution still reads a `damage.before` rule's steps itself,
nothing runs it through `runRule`, and nothing reaches the host before the damage is applied. Floor 904 (887 before L2c, after K7):
17 entries convert. Sixteen ship as v2: Endure-All Bulwark (Last Bastion), Night's Glamour (`witch-moon-foundation`), Elemental
Dominion (`druid-warden-of-the-elements-mastery`), the Guardian class entry (Unstoppable), Circle of the Void, Pastries of Warmth,
Vial of Featherfall, Bare Bones, Blood-Touched, Book of Yarrow, Conjure Swarm, Frenzy, Specter of the Dark, Valor-Touched, the
Soulweave Cloak and the Two-Faced Aegis Brooch. Stance Fighter (`brawler-martial-artist-foundation`) converted too but stayed v1
(`HELD_BACK`) until RD5 made character creation, level-up, the Demiplane import and the known-stance list read a v2 stance
declaration ([Creation, burden and import (RD5)](#creation-burden-and-import-rd5)). The Druid class entry's Retracted Shell converts; the entry stays v1 for Cannonball's
`featureAction` (G3, converted by G3x). Rejuvenation Barrier and Spectral Mist convert their effects mitigation (and since G3x the effect a claim
and the source's own action both apply, carried item D2-b).

**Effect options (`EffectDef.mitigation`).** An effect's options become its own `damage.before` rules (`mitigation-<id>`, the
converter's `Automation.mitigation` mapping in the effect's source). The dialog reads them from a held v2 instance's `automation`
(`availableMitigations`, `effect:<instance id>` sources) as v1 read the instance's `mitigation`; the host reads them through the P4
accessor in its incoming-damage path (`MitigationRules.legacyOption`, category classes) as for L1.

**Options that keep their effect** (`preserveEffect`, `preserveAfterIncomingDamage`; only an option of the effect itself, code
`v1-unsupported` otherwise, and only beside the end it keeps the effect from, `v1-ambiguous` otherwise):

| v1 | v2 |
|---|---|
| `preserveEffect: <own name>` on an `endOnMarkedHp` effect | the rule gets `presentation.optionId: <option id>` and `damageGate preserveOnHp` (dropped with v1's "No HP will be marked; the effect is already maintained" when the damage marks no HP); the effect's `hp.marked` end gets `unlessOption: <option id>` |
| `preserveAfterIncomingDamage: <own name>` on an `endAfterIncomingDamage` effect | `presentation.optionId` and `damageGate preserveOnDamage` ("No damage is being taken; the effect is already maintained" when no damage is taken or it is negated); the `damage.after` end gets `unlessOption` |

`applyDamage` passes the applied options of v2 effects that carry `presentation.optionId` as the events' option tags
(`option:effect:<instance id>:<option>`, `rollTags`) to its `damage.after` and `hp.marked` `endEffects` calls, as a roll's
selected options are for its events. The validators (TS and Java, conformance fixtures) allow `presentation.optionId` (alone) on a
`damage.before` rule and let an end on `damage.after` or `hp.marked` name such a rule in `unlessOption`; any other end still names
a before-roll option. The host reads neither gate (v1's host never read the fields; the browser keeps the effect in the sheet it
commits).

**Damage rewards (`conditionalDamageRewards`).** Each reward becomes an automatic `damage.after` rule `damage-reward-<n>` of the
domain card. Its condition is v1's gate: `event.damage.markedHp >= max(1, minHp)`, `loadoutCount(<domain>) >= <min>` for
`loadoutDomain`, and `event.damage.armorMarked == 0` for `noArmorMarked`. Its steps are `change gain hope` with "{source}: gained
{gained} Hope." and `change clear armor` with "{source}: cleared {cleared} Armor Slot{plural}.". The `damage.after` event scope
gains `armorMarked`: the Armor Slots the damage and its costs marked (v1's `armor`); the browser's effect lifecycle event carries
it too. A `damage.after` rule is valid only in a domain card (code `context`, "A damage.after rule runs only from a domain card"),
since the damage resolution applies the rules of active loadout cards: `applyDamage` runs them where v1 applied the rewards (after
the costs, before the options' consequences, in card order; `applyV2DamageRules` in `mitigation-v2.ts`) with the consequence
executor, whose Armor clear now applies the equipped v1 armor's Overflowing (`overflowHope`, as every v1 Armor clear) and reports
its line after the rule's lines. A rule that cannot be applied changes nothing and adds a report line naming the problem. On the
host, the incoming-damage path (`resolveBoneValorDamage`, which recomputes Hope) evaluates a v2 card's `damage.after` conditions
with the committed damage (`PassiveStatFold.eventCondition`; `armorMarked` is the committed Armor Slots, as v1's host read
`noArmorMarked`) and reads their Hope gain and Armor clear (`MitigationRules.damageReward`); any other step, an optional rule or a
condition it cannot evaluate is refused with "This mitigation uses a value the host cannot apply.".

**Unarmored base (`unarmoredBase`).** A code-owned declaration `unarmoredBase {score, trait, thresholdsByTier}` (`thresholdsByTier`
maps tiers "1".."4" to `[major, severe]`, major at most severe) directly in an unconditional passive rule of a domain card, at most
one per source (code `context`/`duplicate`/`bounds`). Without equipped armor, the first active loadout card that declares one sets
the base Armor Score (`score` plus the trait) and the base thresholds of the character's tier, read by the browser's `derivedStat`
and `statBreakdown` and the host's `BrowserStatRules`, as v1 read `automation.unarmoredBase`.

**Stored DM effects.** A DM effect's mitigation preset stays v1 (`convertV1DmEffect` rejects it, `v1-unsupported`), because the
host converts DM effects itself (`DmCustomEffects.toV2`) and keeps that preset on v1; converting it needs the host to emit the same
`damage.before` rules.

**Parity.** `l2c-mitigation.test.ts` resolves every effect with mitigation of the released entries (held as the v1 instance and as
the v2 instance the host batch builds) through v1's `computeDamage`/`applyDamage` over randomized damage, sheets and selections,
several hits in a row (options, blockers, arithmetic, kept and ended effects, report, sheet); Blood-Touched and Valor-Touched with
random loadouts, Armor Slot costs and Overflowing armor; Bare Bones' derived stats and breakdown with and without armor.
`MitigationRulesTest` and `OnlineSessionServerTest` cover the host.

**The maintenance receipt.** As for v1, `applyDamage` raises the `hpMaintenance` receipt of a v2 effect its own `preserveOnHp`
option kept while the damage marked HP. The host's `hp.marked` of the saved change (`HostEffectLifecycle`) passes the effect's
`unlessOption` as an option tag when the receipt rose by 1 against the previous sheet (`WitchEffects.maintenancePaid`, shared with
v1), so Night's Glamour is kept when another option of the same damage cleared the Stress its maintenance paid, as in v1
(`HostEffectLifecycleTest`).

**Differences from v1.** None in resolution or report. Like v1's host, the host reads `noArmorMarked` (`event.damage.armorMarked`)
as the committed Armor Slots the damage marked, while the browser (v1 and v2) also counts Armor Slot costs; that difference is v1's.
An effect's `damage.after` rule or `unarmoredBase` would never run, so both validators reject them inside an effect (code `context`,
conformance fixtures); the host skips an inactive card's rewards as the browser does.

**Not delivered by L2c** (inventory rows still owned by L, each with its blocker):

- `EffectDef.dicePool`, `ActionDef.rollDicePool`, `Automation.dicePool` (Prayer Dice): the only user, the Seraph class entry, is
  blocked by these fields alone since K7 released its `ActionDef.target` (Life Support). Next step: two reusable extensions, an
  effect whose key and name are templated from its bindings (one effect per kept die, "Prayer Dice <n> (<value>)") and a step that
  ends the running effect instance itself (`removeEffect` removes every effect of a key, so spending one die would end all dice of
  the same value), plus the sheet's pool controls (spend a die for Hope, remove a die) as generic effect actions.
- `storeRoll` (Sparkleweave) and `storeHalvedDamage` (Claws of Yifang): typed effect-instance `params` (browser
  `validationProblem`, host `SourceAutomation.validate`) and an `effectParam(key, name, default)` expression (browser, host
  evaluator, evaluation conformance fixtures), as proposed in L2a; not built.
- `endEffectIfNoHp`: its only user, Shield Aura, was held by `ActionDef.target` and `exclusiveSource` (K; both convert since K8); the proposed
  `event.damage.markedHpWithout` consequence value is not built.
- `protectionZone` (L2b) and an attachment's mitigation (Valorstone, `v1-attached-mitigation`) stay open as before.

Since L3, `storeRoll`, `storeHalvedDamage`, `endEffectIfNoHp` and DM mitigation presets convert; see
[Remaining mitigation rows (L3)](#l3-remaining-mitigation-rows). Since Z3 the dice pools convert; see [Z3: dice pools](#z3-dice-pools).

### L3: remaining mitigation rows

Built on L1's declarations and L2a–L2c's consequences, with two reusable extensions and one host change. Floor **938/994** (935
before L3, after G3x and K9): Sparkleweave (Capacitor, `storeRoll`), Claws of Yifang (Channeling, `storeHalvedDamage`) and Shield Aura
(`endEffectIfNoHp`, the last field holding it since K8) convert and ship as v2.

**Typed effect-instance bindings.** A held v2 effect instance's automation is validated with its saved bindings typed as `params`
(`ValidationOptions.params`, scalar types `number`, `string`, `boolean` by name; the browser's `validationProblem` in dispatch.ts
types them from the instance's saved `params` as `effectParams` reads them, the host's `SourceAutomation.validate(category, name,
params)` with `SourceAutomation.paramTypes`, used by `PassiveStatFold`, the batch's effect source and `MoveValidator`). Every source
automation of the validated catalog reads them; the validation conformance cases pass `options.params`. Before L3 a held instance
whose rules read `params` (an effect with bindings) was an invalid source.

**`effectParam(key, name, default)`** (expression.ts, evaluate.ts, the host's `Expressions`/`HostEvaluator`, in the host subset):
the saved binding `name` (a literal binding name) of the first held effect with the key (its name without one, as `hasEffect`),
when it is a scalar of the default's type; otherwise the default (no such effect, no such binding, another type). The type is the
default's scalar type (`number`, `string` or `boolean`; anything else is code `expression`, and a non-scalar default at runtime
`value`). Sheet query `effectParam` (`CharacterQueries`, host `SheetQueries`); the runtime answers it from the staged effects, whose
snapshots now carry `params` (an effect applied earlier in the run carries its evaluated bindings).

**`event.damage.markedHpWithout`** (the `damage.before` scope only, both validators): in a mitigation's consequences, the HP the
damage would mark after replacements without this option, with the other applied options and the same dice (v1's counterfactual
`computeDamage`), and 0 for a negated damage; 0 before the damage is resolved and when the rule does not read it (damage.ts computes
it only for a rule that reads it, on the sheet before the damage is applied).

**v1 conversion** (`mitigation` in convert-v1.ts, in v1's order: after `effect`, before `gainHope`; `endEffectIfNoHp` after
`endEffect`):

| v1 field | v2 |
|---|---|
| `storeRoll: EffectDef` | the `damageDice` binds `dice`; a `branch` on `results.dice.total > 0` around v1's line "<name>: stored +{stored} for your next magic damage roll." and `applyEffect` of the converted effect with binding `stored = results.dice.total`. The value of each of its roll options with the ID `stored` becomes `params.stored`, and the text gets " Stored: +{stored}." (v1's literal text, braces doubled). Without a `roll` v1 never stores (`v1-unsupported`); an effect with `die` is `v1-unsupported`. |
| `storeHalvedDamage: EffectDef` | a `branch` on a positive total (`max(0, floor(amount) - ceil(floor(amount) / 2)) + effectParam(<name>, "stored", 0)`) around v1's line "<name>: stored {amount} damage ({total} total) for the next damage roll with {source}." (read before the replacing effect is applied) and `applyEffect` with binding `stored` = the total; the text gets " Stored: {stored} damage.". Only beside `halve` (`v1-unsupported` otherwise). |
| `endEffectIfNoHp: name` | a `branch` on `event.damage.markedHp == 0 && event.damage.markedHpWithout > 0` around `removeEffect` of that key. |

**DM mitigation presets (K6 follow-up).** `DmCustomEffects.toV2` emits each v1 mitigation preset as the effect's own automatic
`damage.before` rule `mitigation-<preset id>` (label the effect's name; a `require` on the damage type with v1's "Magic damage
only"/"Physical damage only", then the `adjustDamage` of its `halve`, `double`, `negate`, `reduce` or `severity`), after the option
rules and before the roll-expiry rule, exactly as `convertV1DmEffect` converts the stored v1 instance (shared fixture
`dm-custom-effects.json`); `v2Blocker` no longer names mitigation, so the DM dialog creates such an effect as v2. A preset spends no
DM use (v1's damage resolution never did). Saved v1 DM effects with presets of exactly the shape `createV1` writes (passive, an
optional damage type, one damage rule whose `reduce`/`severity` is an integral number from 1 to 100, written 2 or 2.0) convert on hydration (Q2's `migrateStored`, `q2-stored-dm-effects.json`); any other shape
stays v1 on both sides, so existing saved effects keep working.

**Differences from v1.** A stored effect is a v2 instance whose stored value is its saved binding `stored` (v1 overwrote the option's
`value`). A v1 stored-value effect held at the upgrade keeps its amount: the one-time data migration (`convertV1EffectInstance`, Q3)
seeds `params.stored` from its `stored` roll option's value, so a later `storeHalvedDamage` adds to it as in v1. An ended effect keeps
DM-managed and permanent effects (L2a). Report lines, stored values, texts and ends otherwise match v1.

**Not converted (named blockers).**
- `EffectDef.dicePool`, `ActionDef.rollDicePool`, `Automation.dicePool` (Seraph, Prayer Dice): the agreed extensions are not built.
  Besides an effect whose key and name are templated from its bindings and a step that ends the running effect instance, parity needs
  the pool's sheet surface: v1 shows the kept dice in a vital box (`dicePoolControls`, also in the quick-access tray) with per-die
  "spend for Hope" and "remove" controls, hides the pool's effects from the effect list, and `persist.ts`/`automation-state.ts`
  mirror the pool as `pool-<id>` state. Proposed: (1) `Effect.keyTemplate`/`nameTemplate` filled from bindings; (2) a
  `removeEffect {self: true}` step valid only in an effect's own rules; (3) `Effect.presentation.pool {id, label, value}` that groups
  an effect into a named dice-pool display, with the effect's own action rules (spend for Hope, remove) as its controls; (4) the
  roll step keeping the highest dice (`roll {keepHighest}`) with a `forEach` applying one effect per kept die. Not built in L3.
- `protectionZone` (L2b): no generic zone mechanism fell out of L3; it stays with Zone of Protection's K blockers.
- An attachment's mitigation (`v1-attached-mitigation`) stays open as before.

**Parity.** `l3-mitigation.test.ts` resolves every converting field (randomized damage, sheets, held effects, dice and selections,
four hits in a row so stored values accumulate) and Sparkleweave, Claws of Yifang and Shield Aura's held effect through v1's
`computeDamage`/`applyDamage` and through the converted rules: arithmetic, dice, blockers, costs, report, stored values, texts, kept
and ended effects, and that the stored instance is a runnable v2 source; the stored Capacitor value is offered on the next magic
damage roll as v1's option. Validation and evaluation conformance cases (TS and Java) cover `markedHpWithout`, typed `params` and
`effectParam`; `DmCustomEffectsV2Test`, `k6-dm-effect.test.ts`, `DmCustomEffectsQ2Test` and `q2-stored-copies.test.ts` the DM
presets. The host reads none of the stored or ended fields (the browser's applied sheet is what the host stores, as for v1):
`MitigationRulesTest.readsTheConvertedL3OptionsLikeTheirV1OriginalsAndValidatesStoredEffectsWithTheirBindings` compares the host's
read with the v1 options and validates the stored effects with and without their bindings. v1's `/api/feature` test of Shield Aura is
pinned to the v1 catalogs (`V1_ENGINE_TESTS`); `liveV2ShieldAuraRecastMovesOnlyTheCastingActorsProtection` casts the live v2 card
through the batch. The v1 DM-effect host tests that needed a v1 instance keep one with a damage-tag modifier pair instead of a
mitigation preset.

### Z3: dice pools

Floor **978/994** (977 before Z3, after RD3): the Seraph class entry (Prayer Dice, `Automation.dicePool`, `ActionDef.rollDicePool`,
`EffectDef.dicePool`; Life Support's `target` already converted with K7) converts and ships as v2. Built from L3's proposal with
reusable primitives only; nothing names a feature.

**Primitives.**
- `highest(number[], n)` (expression.ts, evaluate.ts, the host's `Expressions`/`HostEvaluator`, in the host subset, evaluation and
  validation conformance cases): the `n` largest numbers, largest first. It replaces L3's proposed `roll {keepHighest}`: v1 keeps
  the highest faces *sorted* (the die names, the vital box order and the "Available" line follow that order), which a keep flag on
  the roll's dice (in roll order) would not give.
- `forEach.index` (both validators, runtime, the host's `PassiveStatFold`): the item's zero-based position, for the die's position.
- Effect texts from bindings (runtime.ts `fillBoundTexts`, also in the damage resolution and the rest executors): an effect with
  `bindings` fills its name and its own rules' labels and descriptions as it fills its text (I7). The key stays literal (L3's
  proposed `keyTemplate` is not needed: a die ends itself, so no rule names one die by key); validation checks each placeholder.
- `removeEffect {self: true}` (JSON Schema: `self` excludes `key`, `target`, `fromSource`; a step without `self` needs `key`):
  ends the running effect instance (the source `effect:<id>`) only, not DM-managed. A held instance is validated as a one-entry
  catalog, so validation cannot tell an effect's rules from a source's; the runtime (and the damage resolution) refuse it outside an
  effect (code `context`), the rest executor refuses it, and the host's watch rules never apply it (`isHostWatch`).
- `presentation.dicePools [{label, effect, face}]` (JSON Schema only; `face` a binding name): the pool's display. The sheet
  (`dice-pool-v2.ts`, view.ts) shows, in the header vital box and on the feature's quick-access card, the held effects of key
  `effect` in effect order with their saved binding `face` and, as each die's controls, the die effect's own sheet action rules
  (`texts.button` text, the description as title, the label as accessible name, disabled with the rule's blocker), run and
  committed through `v2RunAction`; "No dice rolled" without dice. The dice are drawn at once from the sheet (controls disabled until their
blockers are read), so a re-render never shows an empty box; the blockers fill only a box that is still current. Effects of such a key are left out of the effects list, its tab count
  and the effects panel, and so is every v1 `dicePool` die, as v1 hid them (one rule, `isPoolDie`, for all three). This replaces L3's proposed `Effect.presentation.pool`: the source names the pool, the dice need no new
  effect field and the host's effect validation is unchanged.

**v1 conversion.** `Automation.dicePool {id, label, count, sides, extraByFeature}` becomes `presentation.dicePools` (effect = the
pool label, face `value`). `rollDicePool: true` (an action without steps of its own; `v1-ambiguous` otherwise or without a pool)
adds after the cost and uses, as v1's `runAction`: `let poolCount = max(0, floor(<count>))`, `let poolExtra` (the extra dice of the
features the character has), a `roll` of `poolCount + poolExtra` dice (none when `poolCount` is 0), `let poolKept =
highest(faces, poolCount)`, `removeEffect` of the pool label (v1 clears the pool's dice), a `forEach` (with `index`, at most 100 dice)
applying one die effect per kept face (bindings `n = index + 1`, `value = face`), and v1's two report lines ("Rolled 3d4, keep
highest 2: 1, 4, 3." / "Rolled 2d4: 4, 3." / "Rolled 0d4: no dice (Spellcast trait is 0 or lower)." and "Available Prayer Dice: 4, 3."
or "...: none."), `explicitReport`. The die effect (`poolDieEffect`): key the pool label, name "<label> {n} ({value})", buff,
duration `session`, stacking `stack`, with rules
- `trigger-spend` (after-roll, `on: any`, `audience: any`, optional; v1's die `rollTriggers`): `removeEffect self`, then
  `rollModifier {value: params.value}` (v1's host ends the die before it adds `addDice`), label "Prayer die: +{value}" and v1's
  description, no source use (v1 `usesSource: false`);
- `mitigation-spend` (`damage.before`, optional; v1's die `mitigation`): `adjustDamage reduce params.value`, then `removeEffect self`,
  label "Prayer die: reduce by {value}". v1's `requiresEffect` names the die itself, which holds while the die offers the option;
- `action-hope` (v1's "+" control): a leading `require` while Hope is below its maximum (v1 disables the button at full Hope),
  `removeEffect self`, `change gain hope params.value as gained` (capped, as v1) and v1's line "Spent die {value}: gained {gained} Hope."
  (`texts.reportTitle` the pool label, v1's title; `explicitReport`);
- `action-remove` (v1's "×" control): `removeEffect self`, `noReport` (v1 logs nothing).
v1's own code labels every pool's dice "Prayer die"; the converter keeps that text.

**Saved dice.** A held v1 die (`dicePool`, `counter`, named "<pool> <n> (<face>)" by v1's roll, until session) converts in the
one-time data migration (`convertV1EffectInstance`, `convertV1PoolDie`) to the die effect the v2 roll applies, keeping its ID, with
`params {n, value}`; a renamed die stays v1 (`v1-shape`). There is no `pool-<id>` state for a v2 source: the dice are the effects
(v1's mirror is read only for a v1 owner, so a hydrated v2 Seraph drops it on the next save). The migration's verification
(`observe`) compares a pool die by its face (v1 `counter.value`, the converted die's saved binding, `poolDieFace`) and leaves v1's
`pool-<id>` mirror out of the comparison; `data-migration.test.ts` migrates a Seraph with held dice end to end (verified, then a die is
spent for Hope) and `Q3DataMigrationTest` checks the host keeps the migrated dice as valid v2 sources.

**Host.** Nothing new: the batch applies the dice (`applyEffect` with the filled definition and `params`), the after-roll rule's
`rollModifier` is authorized by the die's own stored rule (G2b), `removeEffect` by ID, the Hope gain as any `change`, the session
use as any counter; a new session ends the dice by their duration and resets the use. `MitigationRules.legacyOption` reads a die's
option as v1's (the reduction and the die's end are the browser's damage resolution, as for every v1 option).

**Parity.** `z3-dice-pool.test.ts`: the live entry equals the converter's output; rolling (spellcast -1..4, with and without Devout,
random faces, earlier dice replaced) gives v1's report lines and dice (names, faces, order, duration) and the once-per-session
blocker; the dice are runnable v2 sources with typed bindings; another character's roll offers each die's trigger with v1's label and
the click commits `removeEffect` of that die and `rollModifier` of its face (another die of the same face stays); the pool display
(header box, controls' text, titles and disabled state, effects tab count) and the Hope spend (Hope 0..6) and removal match v1's
`dicePoolControls`; the mitigation (`computeDamage`/`applyDamage`, random dice and damage) matches v1's; v2 dice survive a save and
load; a v1 Seraph with held dice hydrates to the v2 entry, drops the `pool-prayer` mirror and its dice migrate to the v2 die effects.
Host: `liveV2PrayerDiceRollSpendOnAnAllysRollHopeAndSessionEnd` (roll, second roll refused, spend on an ally's roll, a forged roll
change refused, Hope spend, new session) and `MitigationRulesTest.readsAPrayerDieOptionLikeV1AndValidatesTheDieWithItsBindings`.
v1's `/api/feature` die test `prayerDiceSpendOnPlainAndAllyRollsOnceAndExpireWithSession` is pinned to the v1 catalogs.

**Differences from v1.** A die's removal line in a chat report names the pool's key ("ended Prayer Dice"), not the die's name (the
batch's `removeEffect` carries the key). The pool rolls at most 100 dice (the `forEach` bound). Held v1 dice convert only with the
one-time data migration; until it runs, a hydrated v2 Seraph's held v1 dice stay hidden (as v1 hides every `dicePool` die) and its
pool box does not show them (the host no longer serves their v1 roll trigger for a v2 feature).

### Hope reward alternatives (I8)

Task I8 converts v1's `Automation.hopeReward`: on a roll with Hope the roller may take a reward **instead of** the Hope claim (v1's
second chat-card button: "Gain a Slayer Die instead of Hope", "Gain 1 Favor instead of Hope", "Remove 1 Fear instead"). The primitive
is generic, `rollReward {instead: true}`; it names no feature.

**Shape (`isInsteadRewardRule`).** An *alternative reward rule* is an optional after-roll rule of the roller (`trigger.activation:
"optional"`, audience `self`, not `repeatable`; a `label`, `texts.chatButton` and `section: "result"` place and word its button) with
exactly one top-level `rollReward {instead: true}` step, which takes no `hope` or `stress`, and at least one other step: the reward
(`change`, `changeFear`, ...). Anything else with an `instead` step rejects with code `context`; a bonus `rollReward {hope, stress}`
keeps its own shape (`isRollRewardRule`, which an `instead` step is not part of).

**Runtime and roll card.** The step emits `{type: "rollReward", source, instead: true}`, a posted-roll change (`isPostedRollChange`),
so the run names its roll in the commit and the batch carries it. The sheet offers the rule's button like any optional after-roll
rule (per-roll claim, condition, blockers) but only while the roll's one reward claim is open: a Hope or critical duality roll that
is not a reaction and whose `rewardClaimed` is `false`. A claim of either kind (a standard claim or an alternative) removes both
buttons when the host's roll update arrives.

**Host.** `AutomationBatch` accepts the `rollReward` operation only as a change of the posted roll authorized by a step of the
run's rule with `instead: true`, and applies it under the standard claim's checks (`OnlineSessionServer.handleRollReward`): a
duality roll with a claim marker, not a reaction, with valid Hope and Fear dice, claimed by the roller (the rule's `self` audience),
not yet claimed, with Hope and not critical (a critical's Stress clearing has no alternative, as in v1). It sets `rewardClaimed` on
the roll, which the batch's transaction saves and broadcasts with the rule's other changes, so the claim and the reward commit or
fail together, and a standard claim afterwards (or another alternative) is refused (400, "already claimed"). The rule's condition
stays with the client, under the roll trust boundary. `/api/roll-reward` reads v2 sources only (task M3).

**Converter.** `hopeReward {removeFear | favor | resource, amount, roll}` becomes one alternative reward rule. Its trigger is
`on: <roll>` (`rollTarget`), its condition v1's gate (`!event.roll.critical`, and for Favor and Fear also `!event.roll.successKnown
|| event.roll.success`: v1 offers those only when a known difficulty is met, and the Slayer die with none), and its steps the claim
marker, the reward and v1's report line ("Instead of gaining Hope from this roll."). `removeFear: n` is a `require gm.fear >= n`
("There is not enough GM Fear to remove.") and a `changeFear clear n`; `favor: n` a `change` gain of the `favor` pool; `resource:
"slayer-dice"` a `require` that the pool (when it declares a maximum) is not full and a gain of `amount`. v1 reads only the
`slayer-dice` and `favor` pools, so any other resource, several rewards, a missing `roll` or an amount outside 1 to 100 reject. One
difference from v1: the Fear button of a table with no GM Fear is disabled with its reason instead of failing on the host.

**Entries.** Seraph Winged Sentinel (Ethereal Visage) converts and is released in the catalog. The Warlock class entry (Favor)
converts too but stays on v1 through the rest/downtime hold-back rule (its downtime move waits for the L2b rest dialog), and the
Slayer foundation stayed v1 for `ResourceDef.session` and `ResourceDef.sessionHope` until RD3 released it. Coverage floor 851/994 (849 before I8, after K4: the
Seraph and Warlock entries now convert in the coverage count).

### Rest and downtime actions (RD1)

Task RD1 runs v2 rest choices (v1 `Automation.rest`, `RestBenefit`) and downtime actions (v1 `timing: "downtime"`, `ActionDef.downtime`)
in the rest dialog. The rest resolution stays code-owned (`daggerheart/rest.ts`): it reads each rule's `restConfig` as a declaration
and runs the rule's other steps on the rest's copy of the sheet (`daggerheart/rest-v2.ts`) at the point of the rest that its event or
downtime timing names. The rest is then saved like a v1 rest (a sheet save, or the host's rest request when the host has a part in it),
so no host round trip comes before the rest's dice. No handler and no feature name is involved.

**Rest hooks, in order.** These are the points of v1's `resolveRestOnSheet`, and RD2-RD5, J5 and K4 build on them:

1. Core: the previous rest's `lockedHp` effects of duration `rest` are released (J5's brew locks), the companion returns (long rest),
   and `event.rest.start` is read: the marked HP, Stress and Armor Slots and the Hope as the rest starts.
2. `rest.started` rules (after v1's extra-move benefits): choices that add moves (`restConfig.extraMoves`) or reroll the rest's dice.
3. The moves, one per slot: the core moves, then the downtime actions (v1 and v2), each followed by the move benefits and then the
   `rest.move` rules whose `restConfig.move` names that move (without one, after every move), with `event.rest.move` and `event.rest.ally`.
4. `rest.completed` rules: the other choices, after the moves and before the rest's own changes.
5. Core: the long-rest `loss`, Wild Surge, effect expiry (`effect.expired` consequences), resource `reset`s and counter refreshes
   ("Period resets" under [Persisted automation state](#persisted-automation-state)); the effects the rest created stay until the next rest.
6. `rest.ended` rules: their conditions are read here, after the resets (where v1 reads `noRecovery`); their steps run after v1's
   post-rest brews (Mutagens), as v1 runs its `noRecovery` benefits.

A downtime action's `restConfig.additional` gives it a slot of its own that uses neither of the two moves (v1 `downtime.additional`,
J5's Mutagens), offered only that action; `afterRefresh` runs its steps after the rest's own changes (J5). A K4 party grant needs no hook of its own: the rest dialog lists the downtime actions and rest
choices of every active v2 source, effects included, so an `Effect.linked {to: party}` effect that carries the action offers it to each
member. A post-rest brew (J5) is a downtime action with `additional` and `afterRefresh`: it takes its own slot and runs after step 5 (the
rest's loss, expiry and resets), where v1 brews, so its effects and costs are not refreshed and its HP cost is no recovery change (see
[J5 and party downtime](#j5-and-party-downtime)).

**Rest choices.** A rule on a rest event with `activation: "optional"` is a switch of the rest dialog (v1's "passive benefits"), on by
`defaultOn`; an `automatic` one always applies and is not offered; `required` is rejected (code `trigger`). The dialog offers a choice
whose `restConfig.rest` (if any) is the rest's kind and whose requirements, costs and uses can be met (v1 hides a blocked benefit); its
`condition` is read only as its event fires, and a false condition skips it silently (v1 `condition`: `armorMarked`, `noArmorMarked`,
`noRecovery`). A choice's `restConfig` may declare `rest`; on `rest.started` also `extraMoves` (a slot per move while it is on) and
`reroll` (every rest die rolled twice, the higher kept), which the rest reads before the moves; on `rest.move` also `move` and `bonus`
(the named move recovers that much more, named in its line as v1 does). `longMovesInShort` belongs to a passive rule only. A passive rule's `restConfig` (`extraMoves`, `longMovesInShort`) holds for every rest.

**Downtime actions.** An action rule with `timing: "downtime"` is a move of the rest dialog (the sheet hides it; `timing: "rest"` is
listed nowhere, as in v1). It is offered while its condition holds and its requirements, costs and uses can be met, as `<source>:
<texts.button or label>`. Its `restConfig` may declare `rest`, `additional` and one of `table` (rolled after the steps: `repeat` once for
the number of results, then `dice` per result, reading `outcomes[total - 1]` clamped to the list), `craft` (a consumable catalog ID the
host adds to the inventory, `OnlineSessionServer.craftRecipeConsumables`, within the carry cap) and `forage` (the host rolls the foraged
consumable). The host reads `craft` and `forage` from a v1 action's `downtime` or a v2 rule's `restConfig` alike
(`hostDowntimeMoves`), keyed by the move ID the dialog sends: `act:<legacy key>|<action ID>` for v1, `act:<legacy key>|<rule ID>` for v2
(an invalid v2 source refuses the rest). The host's rest check reads a v2 passive `restConfig.longMovesInShort` like v1's
(`BoneValorRules.longMovesInShort`).

**What the rest runs.** A rest rule's steps run on the rest's copy of the sheet: `require`, `spend`, `use`, `change` of a core track
(gain Hope; clear or mark HP, Stress or Armor, with the healing floor and Overflowing as v1), `change` of a character pool or local
resource (clamped to its capacity), `applyEffect`/`removeEffect` of the resting character, `consumeItem`, `roll`, `table`, `report`,
`branch` and `let`. Rolls go through the rest's roller, so the rest's dice record and reroll apply. Any other step fails the rest with
its name. The report line is v1's: `<source>: <label>: <what it did>` (`spent ...`, `gained N Hope`, `cleared N Stress`, `gained <effect>`,
`ended <effect>`, report texts; `used` when nothing happened), and `texts.report` rewrites it as in v1. `HOLD_BACK_RULES` keeps v1 any
downtime action or rest benefit with a field v1's rest ignores but whose v2 form asks for something (a roll, a sent roll, damage, an
amount); no maintained entry has one.

**Validation** (TypeScript and Java, conformance fixtures `RD1: ...`): `restConfig` directly in a passive rule, a rule on a rest event or
a downtime (or rest) action rule, at most one in a non-passive rule, with only the fields its rule kind reads (code `context`); `bonus`
requires `move`, and a downtime move has at most one of `table`, `craft` and `forage` (code `value`).

**Effects a rest creates** (an applied effect of a rest move or choice) last until the next rest: this rest neither ends them nor
runs their `effect.expired` consequences (`applyRest`'s `keep`, as v1 keeps them by adding them back).

**Accepted differences.** A table's repeat line shows the evaluated dice (`1d4+2`) where v1 shows them as written (`1d4+@instinct`); an
effect a v2 rest rule applies names its source (as every v2 run does) where v1 named the source and action; on a sheet that mixes v1 and
v2 sources, the v2 moves, switches and extra slots follow the v1 ones (each in v1's source order).

**Entries.** 29 entries run live: the 13 the rest/downtime hold-back rule held since R3, which already converted (Arcane Stuffing,
Gyre Cap, Martyr's Grass, Mucin of Slipperiness, Paragon's Chain, the two Alconite Crystals, Croakroot Pad, Quill of Memory, Tome of
Ancient Knowledge, Witherroot Charm, Resonant Harness and the Warlock class entry with its Favor tribute), and 16 that now convert
(the Elf, Frostborne, Dormant Sigil Armor, Patchwork Bastion, Trollhide Cuirass, Blessed Anlace, Premium Bedroll, Insomniac's Periapt,
Temporal Sanctuary, Timekeeper's Pendant, Forager, the Potioncraft Kit and the four recipes). Mutagens (J5) and Martial Preparation (K4) convert later (see [J5 and party downtime](#j5-and-party-downtime)). Still v1, with their owners: Shapeshifter (converted by I6, `ancestryChoice`), Clank (converted by RD5, `creation`), Duneborne (`restReroll`, a named RD3 blocker), and the
benefits that needed RD2's fields: Potion of Stability, Sleeping Sap, Sweet Moss, Pipeweed, Hopekeeper Locket and Soothing Speech
converted in RD2 ([Rest gating and targets (RD2)](#rest-gating-and-targets-rd2)); Recovery, Safe Haven and Armorer keep named blockers there. Browser
parity: `rd1-rest.test.ts` (each live entry and the rest order against its v1 original, the K4 effect hook, the conversion); host:
`OnlineSessionServerTest.v2RecipeDowntimeMovesCraftTheirCatalogConsumableWithinTheCarryCap`, the live Forager test and
`BoneValorRulesTest.v2LongMovesInShortAllowsOneLongRestMoveLikeV1`. Coverage floor 928/994 (912 before RD1, after K8).

### Rest gating and targets (RD2)

Task RD2 converts the rest benefit gates and the move modifiers on RD1's rest events, with **primitives, not a handler**. Floor **944/994**
(938 before RD2, after L3). Six entries are released: the Potion of Stability, Sleeping Sap, Sweet Moss and Pipeweed (`consumeItem`), the
Hopekeeper Locket (`minHope`) and Soothing Speech (a `RestMoveModifier`). Armorer, Recovery and Safe Haven keep named blockers (below).

**Gates.** A rest benefit's `requiresEffect`, `excludesEffect`, `requiresFeature`, `excludesFeature`, `requiresResource`, `resourceEmpty`,
`minimumHope`, `requiresZeroHope` and `loadoutDomain` are leading `require` steps in v1's `actionBlocker` order, ahead of the benefit's uses,
costs and steps. The rest dialog hides a choice whose `require` fails (`v2RestBlocker`), as v1 hides a benefit its blocker blocks. Unlike a
sheet action, `requiresFeature` reads `hasFeature` (v1's blocker), not the sheet button's own feature list, and nothing is a rule
condition (a rest choice's condition skips silently; it never hides). `usesSource: false` drops the source's use, as v1's blocker and
`runAction` do. `keepItem` is a documented no-op (only the sheet button reads it; a benefit on a consumable converts with no automatic
consumption, v1's rest consumes only through `consumeItem`). `weaponRange` and `weaponRanges` reject as inert, as on any plain action.

**`consumeItem`** is a trailing `consumeItem {amount: 1}` step after the benefit's own steps (v1 consumes after `execute`), on `rest.started`
(extra-move), `rest.move` and `rest.completed` benefits; v1 never consumes for a `noRecovery` or `reroll` benefit, which reject. Only an item
or consumable source converts it. A move benefit that reports nothing (a `bonus` or an item alone: v1 runs `execute` only for a benefit with
steps or a cost) adds no line (`runV2RestRule` `quiet`, used for `rest.move` choices).

**`minHope`** (v1: a benefit applied after the moves is skipped with "<source>: requires N Hope; skipped." while the Hope as the rest started
is lower) is a `branch` on `event.rest.start.hope >= N` around the benefit's steps (its costs and item included) whose else reports
"requires N Hope; skipped."; the blockers stay outside the branch. It rejects on `extraMoves`, `move`, `reroll` and `noRecovery` benefits,
where v1 ignores it.

**Move modifiers** (`Automation.rest.modifiers`, always on) are automatic rules `rest-modifier-<n>` on `rest.move`, labelled "Rest move
benefit" (v1's line is "<source>: Rest move benefit: ..."), whose `restConfig` carries `move`, `rest` and `bonus`. `target: "ally"` is the
rule condition `event.rest.ally`; the rest reads a rule's condition for its `bonus` as the move starts (a bonus under a false condition is
not added) and again as the rule fires. The automatic rules of a move run before its switched benefits, as v1 runs its modifiers first.
`note` rejects (v1 prints it as a line of its own beside the steps' line; a v2 rest rule reports one line) and a modifier with neither
steps nor a bonus rejects (v1 applies nothing).

**A dice amount** (`clear 1d10 HP`, Sweet Moss) is a `roll` step and a `change clear` of `results.<as>.total`; when the roll is one die with
no bonus the rest records the die with the track it clears, as v1 does, so the rest card shows the recovery.

**Named blockers** (code, field, owner of the extension; all converted by Z2 with these extensions, see
[Z2: cross-actor and post-rest moves](#z2-cross-actor-and-post-rest-moves)):
- `RestBenefit.chooseAlly` (`v1-rest-ally`, Recovery) and `RestMoveModifier.repairAllies` (`v1-rest-ally`, Armorer): v1's host pays the
  benefit and changes the *other* characters' sheets (an effect, Armor Slots with Overflowing's Hope) inside the rest request. A v2 rest runs
  on the resting character's sheet only. **Proposed reusable extension:** the rest request carries cross-actor operations (the rest run's
  `selectTargets`/`forEach`/`change {target}` and `applyEffect {target}`, recorded as the batch records them, with the linked-actor
  snapshots K7 sends), which `resolveBoneValorRest` applies to the allies' stored sheets in the rest's transaction and refuses when an
  ally's sheet changed (409). Recovery also needs `EffectDef.consumeLongRestMove` and `EffectDef.rest` (RD3), whose effect the ally's rest
  reads.
- `RestBenefit.castBeforeRest` (`v1-rest-cast`, Safe Haven): v1's dialog casts the card's host action before the rest and hides the benefit
  once its effect exists; that effect carries `EffectDef.rest.extraMoves` (RD3). **Proposed extension:** a rest-started host action
  request (the dialog runs the source's action through the automation batch, then resolves the rest on the refreshed sheet).

**Accepted differences.** (1) v1 adds the rolled dice to a dice amount's line ("cleared 4 HP (1d10) (1d10 = 4)"); v2's line names what
changed and the die is in the rest's dice records. (2) The Locket's skip line is "<source>: <label>: requires 6 Hope; skipped." where
v1 prints "<source>: requires 6 Hope; skipped.", and at 0 Hope v1 hides the switch (its Hope cost cannot be paid) where v2 offers it and
reports the skip (the cost is not checked while the minimum is unmet). (3) A second `consumeItem` of one stack (both Sweet Moss switches on
a single moss) fails the rest with "None left" where v1 said "no item left to consume"; nothing changes in either. (4) The report of a
choice that mixes with v1 sources follows v1's source order, as RD1.

**Parity.** `rd2-rest.test.ts` compares each live entry with its v1 original (the dialog's moves, switches and slots, the report lines and
the sheet after the same picks and dice, switches on and off, short and long), each gate in the state that meets it and the state that
does not on hand-built sources, and the placement of `consumeItem`, `minHope` and the modifiers; the shared helpers moved to
`rest-parity-support.ts` (also used by `rd1-rest.test.ts`). `rest.test.ts` keeps its v1 rest tests on the pre-R3 originals
(`v1CatalogText`) beside their live v2 form. Host: `OnlineSessionServerTest.restsOfTheRd2EntriesAreCommittedLikeTheirV1Originals` sends the
same committed rest for the v1 original and the live entry and expects the same status and stored tracks and inventory counts, and a
refusal of a Hope gain no picked move grants for both. No v1 test is pinned: no v1 endpoint is driven by these entries, whose rest runs in the
browser.
### Death moves (RD4)

Task RD4 converts the death rows: `Automation.deathMove`, `ActionDef.deathMove`, `ActionDef.doomsday` and `EffectDef.unconsciousHp`,
`spectralHp`, `phaseMovement` and `lifeWard`. The death resolution stays code-owned (browser `death.ts`/`death-view.ts`, host
`DeathMoves`, `handleDeathMove`, `normalizeDeathChanges`): sources configure it with one reusable step, and the Doomsday Potion runs on
primitives. No handler and no feature name is involved. Floor **955/994** (944 before RD4, after RD2).

**`deathMove`, two forms** (`schema.ts`, the JSON Schema, both validators, conformance fixtures `RD4: ...`):

| Form | Contract |
|---|---|
| `deathMove {kind, moves?, bonus?, counter?}` | A death-move declaration, directly in an unconditional passive rule, at most one per source (codes `context`, `duplicate`). `kind` is v1's (`hopeBonus`, `hopeSpend`, `mask`, `undying`, `spectral`, `egg`, `battleHardened`, `unbreakable`, `lifeWard`); `lifeWard` is declared only by an effect, every other kind only by a source (code `context`). `counter` names a counter of the same source with a literal maximum (codes `reference`, `value`) whose use the host spends when the option is used; a `hopeBonus`, `undying` or `lifeWard` declaration has none (code `value`). The host's death resolution reads it where it reads v1's `automation.deathMove`: `OnlineSessionServer.deathSources` (the catalog copy when a compendium folder is set, else the row's stored copy; Copycat's borrowed card too) builds the same `DeathMoves.Source` from it (`DeathMoves.source`), so the options, bonuses, alternatives, rolls and recovery are v1's. A v2 copy the host cannot validate refuses the death move with the validation problem. |
| `deathMove {move}` | A death-move action, directly in an action rule of timing `action` (code `context`), without the declaration fields (code `value`). Its button opens the core death-move dialog with `move` chosen (`V2SheetOptions.deathMove`, as v1's `routeDeathAction`); the run itself never executes it (the runtime fails it with code `interaction`). The button's availability is v1's: `RuntimeContext.deathMoveAvailability` (the sheet's `deathActionBlocker`: every HP permanently marked, or not every HP marked or a Risk It All recovery pending) before the uses, then a `use {deferred: true}` of the source's limit (blocked while it is spent, spending nothing). |

**Uses.** A v1 death-move source with `uses` (Blessed, Battle-Hardened) declares counter `source` and names it in its declaration.
`DeathMoves` checks and spends it in the source's saved automation state (`automationState.sources[<instance>].counters.source`), where
v1 used `usage[<key>]`. A source that has no v2 record yet (a sheet saved while it was v1: no record, or v1's legacy mirror) reads v1's
`usage` entry, which the browser seeds the record from on its next sync, and a use the host spends seeds the record the same way.

**Host-written death state.** `unconsciousHp`, `spectralHp` and `phaseMovement` are written by the host on the Unconscious and Spectral
Form effects its death moves create (`DeathMoves.take`) and read by `DeathMoves.sync`, `normalizeDeathChanges` and
`MoveValidator.phaseMovement`. They stay code-owned core state: the host keeps creating those effects, and an authored effect carrying
one rejects (`v1-unsupported`), as K6 and H1 reject other host-written fields.

**Life Ward.** A v1 `lifeWard` source declares nothing itself (v1 read its kind only to run the host's Life Ward branch of its targeted
action). Its action converts to `selectTargets {from: allActors, includeSelf: false, max: 1}` (another character with a saved sheet,
offline ones included) and its ward effect gets stacking `replaceSourceEverywhere` (v1's host removed the caster's wards from every
character before giving one) and a passive `deathMove {kind: "lifeWard"}`. `DeathMoves.isLifeWard` reads v1's flag or that declaration
of a held v2 instance, so the host's `normalizeDeathChanges` consumes either ward at the holder's full-HP death trigger (1 recoverable
HP cleared instead of a death move) and `removeLifeWards` ends them on the caster's long rest (by `sourceActorId`).

**Doomsday Potion** (`doomsday {effect}`, v1 `rollDoomsday`): `let` the Hope slots (`actor.tracks.hope.max`) and the marked Hope;
`roll` the slots' d12s twice (a slot reads its own first die and, while marked, its second: 2d12 keep the higher); `forEach` finds the
first 12 (`minOf`); a second `forEach` reports each slot up to it in v1's words and, at the first 12, clears every recoverable HP
(`change clear hp all`, the healing floor kept) and all Stress and applies the converted effect; then one scar per slot before it is
marked on the `scars` core track (which crosses out Hope slots and lowers Hope above them; the host's `DeathMoves.sync` runs after the
batch's scar change). The report is explicit (v1's lines); beside `doomsday` only `cost`, `uses`, `usesSource`, `confirm` and `keepItem`
convert. The dice past the first 12 are rolled but never read or shown; each slot's result is independent, so the outcome is v1's.

**Other conversions.** A Mask kind's token gain action keeps v1's table confirmation as `presentation.confirm` (a `confirm` of its own
beside it rejects, since v1 asked both). Fields v1 ignores beside a death-move action, a death move on a weapon, an effect or an
attachment, `uses` beside a kind whose use v1's host never spends, and a Life Ward target other than `actor` reject.

**Entries.** 11 entries run live: Hallowed Heroplate (Blessed), Battle-Hardened, Unbreakable, Life Ward, Cathartoid Egg, Doomsday
Potion, Phoenix Feather, Reliquary of the Sightless Saint, Mask of the Dance Master, the Order of the Ghost Slayer mastery (Spectral
Form) and Reanimated (Won't Stay Dead). Browser parity: `rd4-death.test.ts` (Doomsday against `rollDoomsday` with the same dice, the
death-move buttons, blockers and dialog move on the rendered sheet against v1's, the declarations against v1's metadata, the Mask
confirmation, Life Ward's targets and ward, the conversion's rejections) and the batches it pins in `rd4-death-batches.json`, replayed
by `AutomationBatchRD4Test`. Host: `DeathMovesRD4Test` (every move with the same dice against the v1 originals, uses, a use spent while
the source was v1, a refused invalid copy, `isLifeWard`) and the live `OnlineSessionServerTest` death tests;
`liveV2LifeWardMovesOnRecastEndsOnTheCastersLongRestAndSavesAtLastHp` is the v2 counterpart of the v1 Life Ward test, pinned to the
v1 catalog (`V1_ENGINE_TESTS`).

**Accepted differences.** Life Ward is offered for a character with a saved sheet (v1's host also accepted another player's character
without one, giving it a sheet holding only the ward); a recast replaces only the same source's ward of the caster (v1 removed every ward
of that caster, so a Copycat-borrowed Life Ward and the caster's own one replace each other there); its report lines follow the v2
runtime. The Doomsday Potion rolls one die per Hope slot twice at once instead of rolling until the first 12.

### J5 and party downtime

Task J5 converts Blood Hunter's Mutagens (`ActionDef.mutagens`, `EffectDef.lockedHp`; `blood-hunter-order-of-the-mutant-foundation` is
live as v2) and task K4's remainder converts `Automation.partyDowntime` and `EffectDef.partyDowntimeGrant`. Neither adds a handler:

**`Effect.lockedHp`** (a whole number from 1 to 1000, or an expression evaluated as the effect is applied; only with `duration: "rest"`,
code `effect`; a linked effect carries a literal, code `context`; JSON Schema, both validators, conformance fixtures `J5: ...`). It is v1's
`EffectDef.lockedHp` as a generic field: the instance stores the evaluated number (browser runtime, rest and damage resolutions; the
host's batch refuses anything but a whole number from 1 to 1000 on an effect that lasts until rest), the HP it keeps marked joins
permanently marked HP as the healing floor every clear of HP stops at (`hpHealingFloor`, `DeathMoves.hpHealingFloor`; unchanged
reads), the sheet does not let the holder dismiss the effect and the host refuses a save that drops it before a rest (unchanged v1
rules), and the next rest releases it before its healing (rest hook 1: `resolveRestOnSheet` removes `lockedHp` effects of duration
`rest`). A host-applied watch rule admits a literal `lockedHp` only (`isHostWatch`).

**`restConfig.afterRefresh`** (a downtime action rule only, code `context` elsewhere): the move's steps run after the rest's own
changes (hook 5: the long-rest loss, effect expiry, resets and counter refreshes) and after v1's post-rest brews, before the
`rest.ended` choices, in the order the moves were picked. This is where v1 brews Mutagens, so the brew's effects are not expired by the
rest, its costs are not refreshed by it and its HP cost does not count as the rest's recovery (`noRecovery` reads HP and Stress as the
moves left them). With `additional` the move has a slot of its own; together they are v1's `downtime.additional` brew.

**Rest questions.** A downtime action rule's top-level `choose` steps (explicit `options` only) are asked by the rest dialog before the
rest (`v2RestQuestions`; `RestPick.choices` holds the chosen option IDs by the step's `as`) and bind `results.<as>` as the runtime's
`choose` does. An option is offered while its `condition` holds, and the answer must be `min` to `max` (capped by the options offered)
distinct available IDs, else the rest fails with `<source>: <prompt>: choose <min>-<max> distinct available options` and changes
nothing. While the moves are listed an unanswered `choose` stops the check, so it never hides a move. A rest choice (a rule on a rest
event) cannot ask a question.

**Effect instances read their `params`.** The Mutagens trait effect reads `params.increase`, `params.decrease` and `params.bonus` of its
instance, which task L3's typed held-effect params make a valid source (browser `ValidationOptions.params`, host `SourceAutomation.paramTypes`).

**Mutagens.** The action converts to one downtime rule (`restConfig {additional, afterRefresh}`; only an action with nothing but id,
label, texts, `timing: "downtime"` and `downtime` `rest`/`additional` converts: v1 runs its own cost, uses and steps around the brew, so
any other field is `v1-ambiguous`): `choose` the trait to raise (`increase`) and a different trait to lower (`decrease`), `choose` the
benefits (1 to the maximum `maxBenefitsByFeature` allows, an option's `requiresFeature` its `hasFeature` condition), a `require` that the
traits differ, a `branch` that pays `extraBenefitCost` when more than one benefit was chosen, `applyEffect` of the trait effect
`Mutagens` (bindings `increase`, `decrease` and `bonus`, the base `traitBonus` raised by `traitBonusByFeature`; its passive rule `modify`s
each trait by `params`), one `branch` + `applyEffect` per benefit (each `benefits[].effect` converts as any effect, stacking `replaceKey`
as v1's `addEffect` replaced by name) and, when more than one benefit was chosen, the debuff `Volatile Toxins` with `lockedHp` of the
HP cost. v1's rest order is kept: the previous lock is released before the healing, the brew is after the refresh and has a slot of its
own, and a failure (a pick, or no free HP) changes nothing.

**Party downtime.** A class or subclass feature whose actions are all `timing: "downtime"` and that declares `partyDowntime` keeps no
action of its own. Its rules are two host-applied watch rules (K5's convention: the transition decides): `party-downtime-grant` (enter
of the source, rule condition `!hasEffect("<name> (party)")`) applies the manual grant effect `<name> (party)` whose `linked {to:
"party"}` effect, named after the source, carries the actions (their downtime rules, with their pool bindings), and
`party-downtime-revoke` (exit) removes the grant (`fromSource`). K2's `LinkedGrants` gives every party sheet the linked effect, the
holder's own included, so each member (the owner too) takes the move once from the rest dialog (RD1 lists the downtime actions of
active v2 effects; the label is `<name>: <button>` as in v1), and drops the copies with the grant. The converter needs the source's
name (`convertV1Automation`'s `sourceName`) and rejects another category, a non-downtime action or `conditionalActions` (`v1-ambiguous`);
`partyDowntimeGrant` in a definition is `v1-unsupported` (the host-written copy). Parity: `j5-mutagens.test.ts` and
`k4-party-downtime.test.ts` against the v1 originals (the rest, its order, the host copy), `AutomationBatchJ5Test`,
`OnlineSessionServerTest.aV2MutagensBrewKeepsItsLockedHpLikeV1UntilEitherRest` and `K4HostTest` (grant, copies, removal, v1's
`synchronizeDowntime` leaving a v2 sheet alone; it was retired with v1 in task M).

**Accepted differences.** The Mutagens report line lists each step (`spent 1 HP, gained Mutagens, gained Ironskin, ...`) where v1 gave
one line; the dialog asks for the traits and benefits without v1's default Agility/Strength (nothing is pre-selected); the benefits
are applied in the catalog's order, not the pick order; the lock effect names the Mutagens feature as its source (v1 named Volatile
Toxins) and carries v1's fallback text rather than the feature's. A removed party grant is not re-applied while the feature stays
(v1's host re-added it on every save), a recipient that removed its copy is not given it again (K2), and a sheet that already holds the
feature when the entry is released gets the grant when the feature is next gained (the one-time migration must add it); the holder
sees the grant effect beside its own copy.

**Entries and floor.** The Mutagens entry converts and is live (the Blood Hunter Mutant foundation, +1). The Slayer mastery
(`warrior-call-of-the-slayer-mastery`, Martial Preparation) converts (+1) but stays v1 by a `HOLD_BACK_RULES` rule (so stored and
customized copies stay v1 too): its shared move gains Slayer Dice, a pool the Slayer foundation defines, and a v2 step on a pool only a
v1 source defines fails on a mixed sheet; the foundation stays v1 until `ResourceDef.session` and `sessionHope` convert (task RD3, with
I8's `hopeReward`), and releasing the mastery then needs only removing the rule. Coverage floor 957/994 (955 before J5, after RD4).

### Creation, burden and import (RD5)

Task RD5 converts `Automation.creation` and `Automation.ignoreWeaponBurden`, makes character creation, level-up, the Demiplane
import and the known-stance list read the martial stances of a v2 source, and makes the Demiplane equipment aliases data. It closes
L2. The coverage floor is **965/994** (957 before, after J5). Released: Stance Fighter (`HELD_BACK` is empty now), Clank and the seven other
entries that declared `creation` or `ignoreWeaponBurden` (the Giant, Human and Simiah ancestries, the Wizard School of Knowledge and
School of War and Guardian Vengeance foundations, the Warrior class); they were not held back, they simply convert now.

**`creation` and `ignoreWeaponBurden` steps.** Both are code-owned declarations read without running the rule, like `companion` and
`unarmoredBase`. `{type: "creation", hp?, stress?, evasion?, domainCards?, experienceBonus?, domains?}` (at least one field; whole numbers
from -100 to 100, up to 32 domain names) is v1's `creation`: the starting HP, Stress and Evasion the source adds, the change of the
starting domain cards and Experience bonus, and extra domains for the card pool. `{type: "ignoreWeaponBurden"}` is v1's
`ignoreWeaponBurden` (Combat Training): two-handed weapons use no hand. Each sits directly in an unconditional passive rule (the converter
writes the rules `creation` and `ignore-weapon-burden`), at most once per source, in a class (including subclass), ancestry, community or
transformation entry and not in an effect (`context`; `duplicate` for a second one; the shared JSON Schema and the Java validator say the
same, fixtures `RD5: ...`). A v1 `creation` of a fraction, an unknown field or a source other than those categories does not convert
(`v1-bounds`, `v1-unsupported`, `v1-ambiguous`); v1 truncated a fraction. An empty `creation` and a false `ignoreWeaponBurden` read as
absent and convert to no rule.

**Readers (`creation-declarations.ts`).** `creationGrant`, `ignoresBurden` and `stanceCatalog` return the v1 field or the v2 declaration
of one automation object. The creation allowances (`creationAllowances`, the Mancer's card, Experience and domain steps, the build), the
ancestry swap (`rules.ts`), the testing builds, the compendium text (`describeAutomation`), `creationIgnoresWeaponBurden`, the sheet's
hands check (`ignoresWeaponBurden`, `handsUsed`) and the Demiplane import read them, so every one of them works for a v1 or a v2 source
and a mixed sheet. The host reads none of them (it never builds a character); it validates and stores the steps.

**Martial stances.** A v2 source declares its stances as F2 wrote them (`Automation.stances`): the passive state `knownStances` and the
`shiftStance` action's `choose` (`as: "stance"`, one option per stance whose condition carries `actor.tier >= <tier>`) with one
`setMode` of group `stance` per stance. `stanceCatalog` reads that shape back: the options in order (a stance an action lists twice, as
Stance Fighter's flow shift does, counts once), the tier of the condition (1 without one, with a console warning: the declaration shape is the converter's, and an option without
`actor.tier >= N`, a source with `knownStances` but no `stance` choice, or a stance without its `setMode` is reported once, never read
silently differently), the stance's `setMode` effect (its text is the
stance text) and `chooseTrait` when the branch that shifts into it first asks for a `trait` choice. A source without the
`knownStances` state has no stances. `martialStances` (the known-stance dialog list, the testing builds), `levelUpStances` (including a
multiclass Martial Artist foundation), the creation and level-up validation, the Mancer steps and the Demiplane import use it.
**Where the list is saved.** `setKnownStances` writes the sheet's `knownStances` and the `knownStances` state of every v2 source that
declares stances: a v2 record is authoritative once it exists (a sync only seeds absent slots), so a level-up (or a testing build)
that wrote only the sheet list would leave the shift action's choice at the old stances. A new character's record is seeded from the
sheet list by the sync after the build, as for the element choice. The v1 `shiftStance` dialog (`chooseStance`, `shiftStance`) still reads
v1 `stances` only: a v2 source shifts through its own action, whose choice lists the known stances of the character's tier, and the
v1 dialog's section that saves missing stance choices for an existing character remains v1-only (unchanged from F2).

**Demiplane aliases.** A catalog entry may list `aliases` (other spellings of its name). The import matches equipment by its exact name
first and then by an alias, case, spacing and apostrophe-insensitively, as it matched names before; the ambiguity refusal (two entries for
one spelling) is unchanged. `aliases` is declared on the catalog entry in the shared JSON Schema (at most 32 nonblank names, checked by both
validators, fixtures `RD5: ...aliases`). v1 hard-coded "50ft of rope" for "50 feet of rope"; that spelling still matches when no entry lists
it, and the catalog's own `aliases` for the rope entry is a separate data change (pending the owner's approval). Nothing else in the
import changed.

**`Step.itemId` (named blocker).** The only producer of a step `{op: "inventory", itemId}` is the host's foraged-item claim of a rest, a
v1-shaped chat benefit it builds itself; no catalog authors it, and the v2 forage (`restConfig`, RD1) already commits through the host.
A v2 chat benefit or claim rule has no step that adds an inventory item and the host batch has no such operation, so an authored step
cannot convert. Proposed extension: a step `giveItem {item}` plus a batch operation `addItem` that the host applies to the claimant's
inventory (the consumable's catalog entry, the claim-limit rules of any chat benefit), with the carry-cap check of the forage.

**Tests.** Browser: `rd5-creation.test.ts` (conversion and rejections, the validator contexts, every class against every
creation-granting ancestry built from v1 and from the live catalogs, the subclass foundations and the Warrior, the stances read from v1
and v2, creation and level-up validation and results, the v2 state, the known-stance list) and the Demiplane parity and alias tests in
`demiplane.test.ts`. Host: the shared conformance fixtures `RD5: ...` (`CatalogSourcesConformanceTest`). No v1 test is pinned: no v1
endpoint is driven by these entries.

### I6: ancestry choice

Task I6 converts v1 `ActionDef.ancestryChoice` (the Shapeshifter transformation's Change Shape and Only Skin Deep) with **primitives, not a
handler**: `choose` steps over two new ancestry catalog collections and one new core-owned step. Floor **966/994** (965 before I6, after
RD5): the Shapeshifter entry is released (its downtime moves also needed RD1's rest dialog).

**`replaceAncestry {ancestry, feature}`** (strings or string expressions; action rules only, code `context`, `replaceAncestry requires an
action rule`; it binds nothing) replaces the acting character's ancestry with `ancestry` (a served ancestry name, or the character's own
`character.ancestry`, which may be a mixed "A / B") keeping only its feature `feature`. It is v1's `replaceAncestry` (rules.ts), code-owned:
the heritage rows whose source starts with "Ancestry - " become the kept feature's row (`toFeature`; a row of the same name keeps its
instance ID), the effects whose source is a feature the character loses (or starts with "<feature> - ") end, the HP, Stress and Evasion
creation grants of the old rows (RD5's `creationGrant`, creation-declarations.ts, on the host `AncestryReplacement.grant`: v1
`automation.creation` or the v2 `creation` declaration) are reversed and those of the new row applied (slots clamped to 1..total, marks to
the slots), and `ancestry`, `ancestryFeature` and a testing build follow. The runtime refuses a feature the served catalog does not offer
for the ancestry (`value`, v1's "Choose a valid ancestry and feature.") and a second replacement in one run, and emits the batch operation
`{type: "replaceAncestry", source, ancestry, feature, from: {ancestry, feature?}}` (`from`: the ancestry and kept feature the run read).
The host (`AutomationBatch`) accepts it only from an action rule of the run's own source that declares a `replaceAncestry` step
(the source's v2 rules as the host reads them, as for a `helpAlly` step; otherwise 403 "This rule cannot replace the ancestry.", so no
other source sidesteps the testing-character save check of `CharacterSheetRules`), refuses it in a claim, twice in a batch and when
`from` no longer matches the saved sheet (409, "The character's ancestry changed while this workflow was running."), and `handleAutomationBatch` replaces the rows from its own served ancestry
catalog in the batch's transaction (`AncestryReplacement`, the same rules; a new v2 row gets its instance ID as a hydration assigns it).
The report line is "changed ancestry to <ancestry> - <feature>". Additive wire change: `OnlineProtocol.VERSION` and
`RemoteCompatibility.VERSION` are unchanged (an older host refuses the unknown operation visibly).

**Expressions.** `ancestries()` (the served ancestry catalog's entry names, at most 1000) and `ancestryFeatures(ancestry)` (the features a
character may keep, v1's `ancestryFeatureChoices`: every feature of one ancestry, the first of A and the second of B for a mixed "A / B";
empty when not served; at most 64) are bounded string collections for `choose.optionsFrom`. The sheet supplies the served catalog
(`sheetContext` option `ancestries`; the sheet loads it before it runs a rule that reads it, `readsAncestryCatalog`); elsewhere they fail
`reference` ("The ancestry catalog is not available here"). Both are outside the host evaluation subset (`HostSubset.EXCLUDED_FUNCTIONS`).
`character` gains `ancestry` (the sheet's ancestry text) and `ancestryFeature` (an optional string, absent while every feature is kept),
in both validators, `evaluate.ts` and `SheetQueries.characterOf`. Conformance fixtures: the `I6: ...` cases of validation-conformance.json
and the `character.ancestry`, `character.ancestryFeature`, `ancestries` and `ancestryFeatures` cases of evaluation-conformance.json.

**Rest choices.** The rest dialog asks a v2 downtime move's choices with J5's questions (`v2RestQuestions`, `RestPick.choices` by each
step's `as`), which now read a `choose` as the runtime reads it (`ruleChoice` in runtime.ts): explicit options or `optionsFrom`, each
question read with the answers before it, so Change Shape asks the features of the ancestry its first answer chose. The questions of a
later move are read on the sheet as the earlier moves of the rest leave it (Only Skin Deep after Change Shape). A move that reads the
ancestry catalog asks once the dialog loaded it (`RestOptions.ancestries`), which the rest passes to `runV2Move` for `replaceAncestry`
on its copy of the sheet, as v1's rest ran `replaceAncestry` with the pick's ancestry. A rest that changes the ancestry is committed
through the host's rest request (`restChangesAncestry`), so the host's save check refuses it in the dialog, visibly and changing
nothing, instead of a background save that would leave the refused change on the open sheet.

**v1 conversion.** An action with `ancestryChoice` becomes a sheet action rule `action-<id>` and, with downtime timing, the same steps as
the downtime rule `action-<id>-downtime` (v1's sheet offers the button whatever the timing, since `actionBlocker` exempts `ancestryChoice`
from the rest-only block, and its rest lists the downtime move). `ancestry`: a `choose` "Ancestry" of `ancestries()` and a `choose`
"Retained ancestry feature" of `ancestryFeatures(<chosen>)`; `feature`: one `choose` "Retained ancestry feature" of
`ancestryFeatures(character.ancestry)` without `character.ancestryFeature`. Then `replaceAncestry` and v1's sheet line "Used a downtime
move: <ancestry> - <feature>" (`explicitReport`). Every other action field rejects (`v1-ambiguous`: v1's sheet ignores it, its rest runs
it). `setTransformation` keeps one ancestry feature for a transformation whose feature replaces the ancestry, by v1 `ancestryChoice` or a
v2 `replaceAncestry` step (`replacesAncestry`, rules.ts). The rest hold-back rule (RD1) accepts `ancestryChoice`.

**Differences from v1.** The ancestry and its feature are asked one after the other with the generic selection dialog (v1: one dialog
titled "Change Shape - downtime move" with two linked selects). The rest reports one line, "Change Shape: Change ancestry and choose a
feature: Used a downtime move: <ancestry> - <feature>" (v1: "Change Shape: <ancestry> - <feature>" and the action's own line). In Online
Play the sheet action commits through the batch, which the host applies; v1's sheet button changed the ancestry with a plain sheet save,
which the host's save check refuses for a character that is not a testing character ("Free class and heritage changes require a
DM-marked testing character."). A downtime move in the rest is still checked that way (the rest request), as in v1, but the refusal is
shown in the rest dialog and nothing changes.

**Parity.** `i6-ancestry-choice.test.ts` runs v1's real code (`replaceAncestry`, `resolveRest` with v1's `ancestry` pick, `sheetActions`,
`availableMoves`) and the v2 runtime and rest on the same Shapeshifters (single and mixed ancestries, HP, Stress and Evasion grants, a lost
feature's effect, Only Skin Deep after Change Shape in one rest) and compares the options offered, the report lines, the batch operations
and the sheets. The batches are pinned with the sheet v1's `replaceAncestry` leaves in `i6-ancestry-batches.json`, which
`AncestryReplacementTest` replays on the host (`AutomationBatch` and `AncestryReplacement`; stale, repeated and unknown choices, a
source or rule that does not declare the step, a v2 creation declaration);
`OnlineSessionServerTest.shapeshifterAncestryReplacementCommitsThroughTheBatchAndSurvivesHydrateThenSave` commits the batch over HTTP,
then hydrates and saves the sheet back unchanged and keeps the replaced ancestry. Reuse fixture: "Mask of Many Faces" (an item that wears
the first feature of any other served ancestry). No v1 test is pinned (no v1 endpoint serves the Shapeshifter). The v1 paths (view.ts's
ancestry button, rest.ts's `ancestryChoice` pick, `ancestry-choice.ts`) were retired in task M.

### Resets and rest-coupled state (RD3)

Task RD3 converts v1's reset fields and the rest-coupled fields that can be expressed with the agreed primitives, and adds the host
producers for `session.started` and `scene.ended`. **Floor 977/994** (966 before RD3, after I6). No handler and no feature name is involved.

**Resource resets** (`ResourceDef`, one `resource` step each; v1 reads them in `applyRest` and the host's `resetPeriod`):
- `resetValue` and `minimumReset` (read by v1 only beside `resetOn`; without it the converter rejects them as inert) become
  `reset.to = max(minimumReset, resetValue or the initial value)`, written unclamped like v1 and clamped by the rest's resource sync
  (`periodResourceResets`, "Period resets"). Parity: `rest-resets.test.ts` runs v1 and the converted source through short and long rests over
  combinations of fixed values, trait totals and floors.
- `session` becomes `reset {per: "session", to: 0}`, with `sessionReset` `to: <amount>` (v1's host sets such a resource to that amount at a
  new session, otherwise clears it to 0). A v2 resource has one reset period, so a resource that also has `resetOn` is rejected
  (`v1-ambiguous`; no catalog entry has both); `sessionReset` and `sessionHope` without `session`, and `resetValue`/`minimumReset` without
  `resetOn`, are rejected as inert fields v1 ignores.
- `sessionHope` becomes a rule `session-hope-<id>` on the event `session.started` (no activation, no condition) whose single step is
  `change {track: hope} gain` of the pool's value. Hope is capped by its slots, as v1's `gainTrack`.

**Host producers.** `OnlineSessionServer.resetPeriod` (the DM's scene end and new session) now, for every non-disabled character with a saved
sheet and before the v1 session resources: (1) runs the events `scene.ended` (a new session ends the scene too) and, for a new session,
`session.started` (`PassiveStatFold.runHostEvent`): the automatic rules of active runnable v2 sources whose condition holds, in source and rule
order, with `change` steps of a core track (`hope`, `hp`, `stress`, `armor`) or a shared pool (amounts evaluated in the source's scope, pools
clamped to their capacity) and `report` steps; any other step, a local resource and an expression resource reference fail the rule visibly
("cannot run on the host" in the session message), and a source that cannot run (invalid automation or saved state) that holds a rule of the
event is reported the same way; (2) resets the v2 resources whose `reset.per` is among the event's periods (`scene`; a new session also
`session`), pools and local resources (`PassiveStatFold.periodResets`, the Java twin of `periodResourceResets`), after the events, since a
rule reads the value a reset clears. The message lists them with the character ("reset <pool> to <n>", "gained n Hope"). The browser never runs
these events (it has no producer for them), and a v2 rest never resets a `session` resource. A v1 source the sheet itself holds keeps
v1's session reset by its own `session` resources (the host reads them from the sheet as well as from the catalog files, since a converted
catalog no longer lists them).

**Spellcast rest limits (`automaticRestUse`).** A domain card or grimoire spell with `uses` and a whole `spellcastDifficulty` that has
`automaticRestUse` becomes an automatic after-roll rule `rest-use` on the roll of its own name (`card:<name>`: a duality Spellcast roll that is
not a reaction and is critical or reaches the difficulty; with `automaticRestUseOnAttempt` every such roll) with the step `use {counter:
"source"}` and no report, and `presentation.spellcastCounter: "source"`, a new automation presentation field naming a declared counter
(code `reference` otherwise, in both validators, conformance fixtures `RD3: ...`): the sheet's prose Spellcast roll button is disabled while the
counter has no use left, as v1 blocked it. The roll is sent first; the host does not re-check the use (user decisions: no round trip before a
roll, no anti-cheat). A spell of a grimoire is converted with its own name (the loader and the converter pass it as the entry name, so the
rule matches the spell's `card:<name>` roll tag). Cards: Disintegration Wave, Sensory Projection, Teleport, Pass Through and Plane Gate (Book of
Homet), Runic Lock (Book of Vagras). Accepted difference: v1's host also refused a Spellcast roll of a card outside the active loadout; the v2
button is disabled there too (the sheet's own gate) and the host does not check.

**Entries released (11, floor 957 to 968):** Seaborne (`session`), the Slayer foundation (`session`, `sessionHope`), Strategic Approach, Inspirational
Words, Restoration, Fane of the Wilds (`resetValue`, `minimumReset`), Disintegration Wave, Sensory Projection, Teleport, Book of Homet and
Book of Vagras (`automaticRestUse`).

**The Slayer mastery is live (J5 follow-up).** The foundation's pool is v2 now, so the `HOLD_BACK_RULES` rule that held Martial Preparation
(`partyDowntime`: a shared move that falls back from a pool another source defines) is removed, and so is the `fallbackEffect` clause of the rest
hold (the converted fallback is a plain `branch` that the rest dialog runs, as `k4-party-downtime.test.ts` compares with v1). The catalog entry
`warrior-call-of-the-slayer-mastery` is rewritten as v2. A sheet that already held the feature gets no grant from the host (its watch rule fires
on the enter edge), so the one-time migration (`data-migration.ts`, `addPartyGrants`) records the grant effect for every held v2 feature with a
`party-downtime-grant` rule, as the host's watch rule stores it (id `watch-<random>`, `until`, `source`, `sourceActorId`, the feature's instance key
as `sourceKey`, empty `params`), once, and leaves a dismissed or held grant alone; the verification ignores the effect it adds. Test: the
`data-migration.test.ts` case "the party downtime grant of a held Martial Preparation".

**Group room.** A period reset clamps each pool to its own maximum and then the group room once over every reset value, in v1's resource order
(`PassiveStatFold.clampGroupRoom`, as the browser's `sharedPoolInitials` does after `periodResourceResets`): two pools of one group reset to 2
from 5 and 0 both hold 2 (`HostPeriodResetsTest`, `rd3-resets.test.ts`). The resets are evaluated before the event rules; when one cannot be
evaluated the event rules are skipped for that character (no Hope gain that the next reset would repeat), a change that moves nothing prints no
line, and only a local resource whose value changes is saved.

**Named blockers (no conversion in RD3):**
- `ActionDef.refreshUses` (Cockerel Claw Tea). v1 deletes the `usage` entries of the short/rest (long: and long-rest) periods except the action's
  own, and a v2 source's saved counters of those periods. **Proposed reusable extension:** a step `refreshUses {through: "short" | "long"}` whose
  operation resets the counters of those periods of every source (v2 `counters`, the legacy `usage` map while it exists, the acting source's own
  counters kept), applied by the browser commit and by `AutomationBatch` (`SavedAutomationState.resetCounters` is the host's twin), with its
  report line "refreshed N limited feature uses as if after a <long|short> rest". The v1 path was retired in task M.
- `Automation.restReroll` (Duneborne's Oasis). The reroll is an after-rest chat button (v1 `/api/feature-action {restDie}`) that rewrites a posted
  public short-rest report (the die's value, the line of the report, the resting ally's track) and spends the use. **Proposed extension:** a
  rest report is a chat card with rule-visible dice (`restDice`), and a chat-triggered rule `{type: "event", event: "rest.reported"}` (optional,
  shown on the report for every character holding the source) whose step `rerollRestDie {keep: "higher"}` produces a batch operation that the
  host applies to the stored report and the recipient's sheet in one transaction, refusing a stale or already rerolled die.
- `EffectDef.rest` / `EffectDef.consumeLongRestMove` (Recovery, Safe Haven). A v2 effect can carry a passive `restConfig` rule, but the two
  entries that use these fields are held by RD2's extensions first: Recovery grants the effect to a chosen ally in the rest request
  (`chooseAlly`, `hostOwned`) and Safe Haven casts a host action before the rest (`castBeforeRest`, which also needs `EffectDef.rest.extraMoves`).
  **Proposed extension:** with RD2's cross-actor rest operations and a rest-started host action request, a long-rest move taken in a short rest
  is an effect `ends` on the `rest.move` event whose `event.rest.move` is a long move (the end events already include `rest.move`), and
  `consumeLongRestMove` is `restConfig {longMovesInShort}` on the effect plus that end.
- Unleash Chaos keeps `castTokens`/`spentTokenDamage` (G3x); its `session`/`sessionReset` convert now. Zone of Protection keeps
  `protectionZone` (K9/L); its `resetValue` converts now.

**Host tests of the live v2 entries** (the counterparts of the six `V1_ENGINE_TESTS` pins): `v2SlayerRewardIsExclusiveAndUnspentDiceBecomeHopeOnNewSessionOnly`, `v2TideIsGainedUpToTheLevelAndClearedAtANewSessionOnly`, `v2FaneGainsATokenOncePerCriticalSpellcastRoll` and `v2SpellcastRestUsesCommitThroughTheBatchAndCannotBeSpentTwice` (Teleport, Pass Through, Runic Lock), through real batches on v2 sheets.

**Tests.** Browser: `rest-resets.test.ts` (the new pools in the shared fixture, `resetValue`/`minimumReset` parity with v1 over rests, the
session/sessionHope conversion, the rejection cases), `rd3-resets.test.ts` (`rest-use` against v1's host rule on success, failure, critical and
reaction rolls, the blocked button and its refresh by a long rest, grimoire spells, the rejections). Host: `OnlineSessionServerTest.
sceneEndAndNewSessionMatchTheSharedPeriodResetFixture` (v1 and v2 sheets of the shared fixture, both left with the same session pools and Hope),
`HostPeriodResetsTest` (the event producer, the period resets, the visible refusals). The shared fixture `period-resets.json` now also carries
the Hope and pools the host leaves.

**Converted later.** Z2 built the proposed extensions above and RD2's: see [Z2: cross-actor and post-rest moves](#z2-cross-actor-and-post-rest-moves).

### Z2: cross-actor and post-rest moves

Task Z2 converts the last rest-coupled rows with four reusable extensions and **no handler or feature name**: `RestMoveModifier.repairAllies`
(Armorer), `RestBenefit.chooseAlly` and `EffectDef.consumeLongRestMove` (Recovery), `RestBenefit.castBeforeRest` and `EffectDef.rest`
(Safe Haven), `Automation.restReroll` (Duneborne's Oasis) and `ActionDef.refreshUses` (Cockerel Claw Tea). **Floor 992/994** (987 before Z2,
after Z1): the five entries are released and rewritten as v2 in the maintained catalogs.

**Cross-actor rest operations.** A rest rule (a rule on a rest event or a downtime action) may act on other characters with the
runtime's own steps: `selectTargets` (`all`, or one prompted step per rule, which the rest dialog asks while the choice is on:
`v2RestTargetQuestion`, answered by `RestOptions.targets` keyed by the choice ID), a `forEach` over the chosen targets and, in it,
`change` of a core track (`hp`, `stress`, `armor`, `hope`; the healing floor of the target's copy kept) and `applyEffect` with
`target: locals.<item>`. The rest run (`rest-v2.ts`) stages them on copies of the other characters' host-linked snapshots (K7's
`linkedActors`, passed as `RestContext.actors`; the resting character is never a target: `includeSelf` and a target filter fail the rest
visibly) and records them as the runtime records them (`change {resource: {resource: {actor, track}}, requested, amount, before, after}`,
`applyEffect {holder, id, source, effect, params}` with the `removeEffect`s its stacking makes on that copy). `RestResult.allies` lists them
by rule run (`source`, `kind`, `name`, `rule`, `label`, `operations`); a later rule reads the copies as the earlier ones left them. A rest
with such operations is committed through the host's rest request, whose `result.allies` `resolveBoneValorRest` applies
(`applyRestAllies`) to the other characters' saved sheets in the rest's transaction through `AutomationBatch` (version 1, the resting
character as actor, the source records `expected` as the rest's own sheet holds them), so a change staged from a stale copy answers 409
("The resource changed while this workflow was running"), and nothing of the rest is saved. The host accepts a run only from a rest rule of
a source of the resting character that declares the step with a `target` (403 otherwise) and refuses an operation on the resting
character itself (400). A cleared character's armor reacts as v1's host made it for Armorer: a v2 armor's `armor.cleared` rules run in
the batch (Z4's target armor clears, their lines join the rest report) and a v1 armor's `overflowHope` is given by the rest handler.
`handleFeature` answers a batch rejection with its status. (Task Z5 verified that the rest dialog does run a v2 armor's `armor.cleared` rules for the resting
character's own Armor clears and fixed the host's rest check for them; see [Z5: last entries](#z5-last-entries).)

**Pre-rest cast (`restConfig.cast`).** A `rest.started` choice may name an action rule (action timing) of its own source (code
`reference` otherwise; `context` on another rule kind; TS and Java validators, JSON Schema, conformance fixtures `Z2: ...`). While the
choice is on, the rest dialog runs that rule and commits it as the sheet's button does (`RestDialogV2.cast`, `v2RunAction`), then
resolves the rest on the refreshed sheet; the choice must no longer be offered then (v1: the effect it excludes is held), else the dialog
stops with "<source> was not granted. Reopen downtime after the sheet refreshes.". `resolveRest` refuses a rest whose selected choices
still include one ("Cast the selected <source> before resolving downtime.", v1's message). The cast is an ordinary batch, so its effect,
costs and report (with its invitation) are the action's; no host round trip precedes a rest die.

**Effects with rest declarations.** v1 reads an effect's `rest` as a source's `Automation.rest`; the converter now converts it into the
effect's automation the same way (a passive `restConfig` for `extraMoves`/`longMovesInShort`, choices, modifiers), which the rest dialog
(`v2RestPassives`) and the host's rest check (`BoneValorRules.longMovesInShort` of the effect's automation) already read.
`consumeLongRestMove` is a documented no-op on an effect that lasts until `rest` (the rest that takes the long move ends it anyway);
on any other duration it rejects (`v1-ambiguous`).

**Rest report reroll.** The event `rest.reported` (scope `event.rest.kind` and `event.rest.die {index, expression, value}`; optional
only, code `trigger`) is offered on each unused die of a public short-rest report (`ChatMessage.restDice`), for every character of the
viewing player whose active v2 source has such a rule and can use it (`v2RestRerolls`, `rollbuttons.ts`), labelled as v1's button. Its
step `rerollRestDie {keep: "higher"}` (only in a `rest.reported` rule, code `context`) rolls the die's dice text on the sheet and emits
`{type: "rerollRestDie", source, die, expression, previous, rolled, kept}`; the sheet adds the report (`message {id, ts}`) and commits it
through the batch. `AutomationBatch` accepts it only from a run of a `rest.reported` rule of that source that declares the step (403),
once per batch and not beside a posted roll or claim; the host (`handleAutomationBatch`) loads the report (a public short-rest report of
this hosting session), refuses a die already rerolled or no longer showing `previous` with that dice text (409), and applies the kept
value with v1's shared `applyRestDieReroll`: the report line, the die's recovery and the resting character's track (its sheet joins the
transaction), then posts v1's report lines after the run's report and broadcasts the edited report. The rule's `use` spends the source's
use (the converter's `rest-reroll` rule: `use {counter: "source"}` when v1 had `uses`, then the step).

**`refreshUses {through: "short" | "long"}`** (an action rule or a rest choice, code `context`; on a rest choice the rest dialog runs it on
the rest's copy of the sheet as v1's `runAction` does there, `usage` entries included, so a rest benefit's `refreshUses` converts too): the runtime clears, in the run's staged state, every
counter of the periods `shortRest` and `rest` (`long`: also `longRest`) on every other source of the acting character (legacy mirrors
included), and emits `{type: "refreshUses", source, through, refreshed}`; the report line is v1's ("refreshed N limited feature uses as if
after a long rest"). The host applies it to the v1 `usage` map and the saved counters (`SavedAutomationState.resetCounters` with the
running source kept) only from a rule that declares the step with that period (403). The converter places it after the action's cost and
uses and before its steps (v1's order) and rejects it beside a table or doomsday.

**Hope gained in a rest.** `BoneValorRules.validateRest` bounded the Hope a committed rest may gain by Prepare only, which refused a rest
whose own rules gain Hope. It now leaves the bound out when the resting sheet holds a rest rule (a rule on a rest event, or a downtime
action) with a `change` that gains the character's Hope, or active armor with v1's `overflowHope` (`restGrantsHope`); other rests keep it.
Scope of the relaxation: for such a sheet the host checks only that Hope stays within its slots (the rest's own result is trusted, as the
user decision on anti-cheat checks allows); it does not bound the gain by the rules' declared amounts, which may be expressions or depend
on picks and switches the host does not re-evaluate. A sheet without such a rule keeps v1's Prepare bound.

**Offline.** Without host-linked copies of other characters, a rule that selects every other character finds none and its line says so
("<source>: <label>: no other characters available"), so the player sees the allies were skipped; a prompted ally choice offers nobody and
keeps the rest disabled while it is on.

**Accepted differences.** Ally lines follow the v2 rest report (`Armorer: Rest move benefit: Bo: cleared 1 Armor Slots`, `Recovery:
...: spent 1 Hope, Cy: gained Recovery`) where v1's host printed "Armorer: Bo cleared 1 Armor Slot." and "Recovery: Cy may choose exactly
one long-rest move at their short rest."; an ally whose armor has no marked slot is listed with 0, as v1. The other characters are those
with a host-linked copy (an active character with a saved sheet), and offline a v2 rest changes no other character (v1 required the host).
Recovery's Hope is paid on the rest's own sheet before the rest's resets (v1's host took it after them); Hope is not reset by a rest. The
ally choice is a v2 target question (one select) where v1 listed the campaign's actors. Refreshed uses count the spent uses of sources the
sheet holds (v1 also counted `usage` entries of sources no longer on it; the host clears those entries either way). The Oasis report's
action lines are v1's, posted with the batch's report.

**Tests.** Browser: `z2-rest.test.ts` (Armorer against v1's host repair in short and long rests, the gates and sheetless actors; Recovery's
switch, target question, operations and the ally's long move in a short rest against v1's effect; Safe Haven's switch, slots, refusal
before the cast, the cast's operations and the extra move against v1's effect; the tea's refresh against v1's `runAction` and the counters
it keeps; Oasis's rule and operations), `rd1-rest.test.ts`/`rd2-rest.test.ts` (converter rejections), conformance fixtures `Z2: ...`.
Host: `OnlineSessionServerTest.boneValorRestPaysRecoveryOnceRepairsNamedAlliesAndRejectsDuplicateCommit` (now the live v2 cards: the
ally's armor and effect, the stale copy 409, the undeclared 403, the self 400, the duplicate commit), `liveV2OasisRerollsAnAlliesRestDieThroughTheBatchAndRefusesARerolledOrStaleDie`,
`liveV2SafeHavenCastCommitsThroughTheBatchAndItsEffectGivesTheRestAnExtraMove` and `liveV2CockerelClawTeaRefreshesTheOtherSourcesRestUsesThroughTheBatch`.
The v1 Oasis and Safe Haven tests drive v1's feature endpoint and are pinned to the v1 catalog (`V1_ENGINE_TESTS`). Additive wire
change (a batch operation, a rest result field and a trigger event, sent by the browser its host serves): `OnlineProtocol.VERSION` and
`RemoteCompatibility.VERSION` are unchanged.

### Persisted automation state

Task B stores generic source-namespaced state on the saved sheet as `CharacterSheet.automationState`,
implemented in `web/src/daggerheart/automation-state.ts`. It is a persisted, validated mirror of
legacy feature state. The v2 runtime reads a copy of its `sources` and returns staged non-legacy records. D1's sheet
surfaces pass them to an injected commit callback; they are not connected to the G1 commit helper yet.

```json
{"version": 1, "sources": {"<instance key>": {
  "source": {"kind": "feature", "name": "Rally"},
  "legacy": true,
  "resources": {"rally": 3},
  "counters": {"source": {"used": 1, "per": "session"}, "action-roll": {"used": 2, "per": "shortRest"}},
  "state": {"element": "Fire", "pool-prayer": [3, 1]},
  "entities": [{"id": "wolf-1", "kind": "wolf", "name": "Wolf", "stats": {"hp": 3}}],
  "modes": {"stance": {"mode": "Reliable", "effect": "<effect id>"}}
}}}
```

- Core tracks stay first-class sheet fields (`hp`, `stress`, `hope`, `armorTrack`) and are never stored
  here. `automationState` is omitted when no source has state.
- The shape is closed and validated by `validateAutomationState` (JSON Pointer errors). Map keys,
  entity IDs/kinds and mode IDs are local IDs `[A-Za-z0-9_-]{1,128}` other than `__proto__`,
  `prototype` and `constructor`. `source.kind` is `feature`, `heritage`, `card`, `spell`, `borrowed`,
  `weapon`, `armor`, `item`, `training`, `effect` or `effectFeature`; `source.name` is informational
  (at most 1024 characters). Counter `used` is a nonnegative integer and `per` is a counter reset.
  State values are a finite number, boolean, string of at most 1024 characters or a homogeneous array
  of one of them. Entities have unique IDs per source, non-blank names of at most 240 characters and
  at most 64 finite `stats` with binding-name keys. A mode's optional `effect` is the 1-300 character
  ID of the effect it applied. Maps, arrays and entity lists hold at most 1000 items; a sheet holds at
  most 5000 sources (`MAX_STATE_SOURCES`) with keys of 1-300 characters. When a refresh would need more
  records, including retained ones, the whole saved state is kept unchanged and an actionable problem
  names the count and the limit; nothing is truncated.
- **Per-source map overflow (M1).** A source's `resources`, `counters`, `state` and `modes` maps hold at most
  `MAX_STATE_ITEMS` (1000) entries, exactly as validation allows (1000 is valid, 1001 is not). When a refresh would write
  more (a v1 mirror with more slots, or a v2 source whose absent declared slots would push the record's map past the limit),
  `syncAutomationState` writes nothing: the whole saved state is kept unchanged and it returns a problem naming the source,
  the section, the needed count and the limit (`Automation state was not updated: <source> would need <n> saved <section>
  entries, more than the limit of 1000. ...`). Nothing is truncated or silently skipped. The caller shows it like the source-limit
  problem. The host validates the same bounds in `SavedAutomationState.valid` (maps and entity lists of 1000, 5000 sources),
  so it too preserves such state unchanged; both sides have boundary tests (`automation-state.test.ts`,
  `SavedAutomationStateLimitsTest`).
- Invalid state, or state with a newer `version`, is preserved unchanged and no longer refreshed.
  `automationStateProblem` returns an actionable message: the JSON Pointer path and a repair hint for
  invalid state, both versions and an update hint for a newer version. `readAutomationState` returns
  `undefined` for it. `syncAutomationState` returns the same problem (or the limit problem). Sheet loads
  (`loadCharacter`, the pop-out sheet) show it through the load warning prefixed with the character name,
  and autosave reports a problem through its error callback only when it differs from the last one
  reported for that sheet.

**Source instances.** Top-level rows in `features`, `heritage`, `loadout`, `vault`, `activeWeapons`,
`carriedWeapons`, `activeArmor`, `carriedArmor` and `inventory` carry an opaque per-sheet `instanceId`
(`[A-Za-z0-9_-]{1,64}`). Missing, invalid or duplicate IDs are assigned on normalize/load/save; the first
valid occurrence in that row order keeps a shared ID. New IDs are `<prefix>-<n>` (`feat`, `heritage`,
`card`, `weapon`, `armor`, `item`) drawn from the sheet's `nextInstanceId` sequence and above every number
held by a row or by a saved state key (read even from invalid or newer state), so an ID is never reused:
a removed row's retained record is never inherited by a later same-name row. Assigned IDs are saved and
stay stable across reloads; allocation depends only on the sheet, so every client assigns the same IDs.
`nextInstanceId` is not host-authoritative; the floor above existing IDs keeps merged sheets unique.
Rebuilds that replace a row the character keeps (Brawler's generated unarmed weapon, a reapplied testing
build, a kept ancestry or transformation feature) carry the replaced row's ID by name
(`carryInstanceIds`); a new acquisition, character-builder rebuild or import gets new IDs. Do not derive
meaning from an ID. Nested spells, attachments and borrowed-card snapshots have no `instanceId`.

`instanceId` is not part of item, weapon or armor identity: shared offers, availability, transfers and
stacking (`ChatCards.identity` on the host, offer entries in the browser) ignore it, copies sent to
another sheet omit it, and a receiving row keeps its own ID. Record keys, with the legacy `usage` key
each mirrors:

| Source | Record key | Legacy usage key |
|---|---|---|
| feature, heritage, card, weapon, armor or item row | `<instanceId>` | `feat:`, `card:`, `weapon:`, `armor:` or `item:<name>` |
| grimoire spell | `<card instanceId>/spell:<spell name>` | `card:<card>/<spell>` |
| Copycat borrowed card / its spells | `<card instanceId>/borrowed[/spell:<spell name>]` | `card:Copycat/<card>[/<spell>]` |
| companion training | `<companion feature instanceId>/training:<option id>` | `feat:<option name>` |
| active effect / its granted features | `effect:<effect id>[/feature:<index>]` | `effect:<id>` / `feat:<name>` |

Spell state follows the spell's name, not its position, so reordering a Grimoire keeps it; as with the
legacy usage key, the first of two same-name spells on a card owns the record.

The same local ID in different records, and records of two instances of the same named source, are
independent. Legacy fields that share state by name keep that sharing in their mirrored records.

**Migration.** Until a behavior migrates, its legacy sheet fields remain authoritative and are kept.
Every normalize, load and save refreshes the mirror:

- A v1 source's record is rebuilt with `legacy: true` from legacy fields; no record is written when it
  has no slots. A non-legacy record already saved for a v1 instance is kept unchanged.
- A v2 source (own `rules`) ignores legacy-flagged records. Declared slots (unconditional top-level
  `resource`/`counter`/`state` declarations and `setMode` groups) absent from its record are seeded
  from the same legacy fields; existing values are never overwritten and no empty record is created.
- Records of absent instances are dropped if legacy-flagged and retained otherwise.
- A `usage` entry with the exact legacy key becomes counter `source`. `<key>:roll:<id>` becomes
  `option-<id>` and `<key>:mitigation:<id>` becomes `mitigation-<id>`. `<key>:action:<id>` is shared by
  v1 actions and roll triggers, so it becomes the converter's ID for that shape: `action-<id>` for an ID in
  `actions`/`conditionalActions` (or an effect's `actions`), `trigger-<id>` for an ID in
  `rollTriggers`/`conditionalRollTriggers` (or an effect's `rollTriggers`), both when the ID is in both,
  and `action-<id>` otherwise. A v2 source is seeded from it into whichever of `action-<id>` and
  `trigger-<id>` it declares, so a converted limited roll trigger keeps its spent uses. v1
  `automation.resources` (an effect's `resources`) and v2
  declared resources read `resources` from the sheet, with Copycat's `Copycat/<card>/` prefix removed.

Reserved legacy fields map to the owning source (v1 owners are recognized by their automation shape;
v2 owners declare the slot):

| Legacy field | Generic slot | v1 owner |
|---|---|---|
| `knownStances` | `state.knownStances` | `automation.stances` |
| first active effect with `stance: true` | `modes.stance {mode: <effect name>, effect: <effect id>}` | `automation.stances` |
| `brawlerTrait` | `state.unarmedTrait` | `automation.unarmedWeapon` |
| `element` | `state.element` | `automation.elementChoice` |
| `vitalityBenefits`, `vitalityEffectRemoved` | `state.vitalityBenefits`, `state.vitalityEffectRemoved` | an action with `specialAction: "vitality"` |
| card `banishDifficulty` | `state.banishDifficulty` | that owned or borrowed card |
| `counter.value` of effects whose `dicePool` is the pool | `state["pool-<pool id>"]` (faces in effect order) | `automation.dicePool` |
| an effect's `counter.value` (no `dicePool`) | `state.counter` on that effect | the effect |

A resource a v2 source shares as a pool (`resource {pool}`) is not a slot: shared pools stay in the sheet's
character-level `resources` map under their pool key (see [Shared and cross-source pools](#shared-and-cross-source-pools)).
Only local resources are seeded from `resources[<id>]`; a saved `null` there counts as absent.

These remain legacy-only until their owning task migrates them: `companion` (J), the borrowed-card
snapshot (J/K), `witchTalisman` (K), Lunar Phases, the groups of v1 channel and beastform effects (I/J/K; a v2 instance
carries its own `Effect.group`, task I3),
`permanentlyVaulted`, `resurrectionVaulted`, `transferClaims`, `featureRevision`, `vitalityRemoval`,
effect weapons, and effect resources whose IDs are not local IDs. Summons remain counted resources; no
legacy shape fills `entities`. Remove a legacy field only after its owner reads generic state and
migration/compatibility tests cover the removal.

The browser treats `automationState` as host-authoritative when merging save conflicts. Host partial
feature-state messages (`sheetFeature`) carry it beside `usage` and `resources`, and the browser applies it
like them (`applyFeatureState`). The host otherwise stores it as part of the opaque sheet JSON.

**Period resets.** Saved counters reset at exactly the moments v1 `usage` resets, driven only by the `per`
each counter records (written from its declaration when a `use` spends it), never by a source's name:

| Event | Where | Periods refreshed |
|---|---|---|
| short rest | browser `applyRest(c, "short")` | `rest`, `shortRest`, `scene` |
| long rest | browser `applyRest(c, "long")` | `rest`, `shortRest`, `longRest`, `scene` |
| scene end (DM) | host `OnlineSessionServer.endScene` | `scene` |
| new session (DM) | host `OnlineSessionServer.newSession` | `scene`, `session` |
| v1 `refreshUses` action | browser `runAction` | `shortRest`, `rest` (and `longRest` for `"long"`) |

A refreshed counter is removed from its record (`resetAutomationCounters` in automation-state.ts, host
`SavedAutomationState.resetCounters`), as v1 removes the `usage` entry, so a counter spent before this rule
existed recovers at its next reset. Legacy mirror records are rebuilt from `usage` (the host refreshes them
too); invalid or newer saved state is left unchanged. The host counts refreshed v2 counters in the scene/session
chat report and sends the refreshed state in the `sheetFeature` message.

On a rest, v2 `resource` declarations follow v1's rest rules for `resetOn` and `longRestLoss`
(`periodResourceResets` in runtime.ts, applied by `applyPeriodResourceResets` in dispatch.ts): on a long rest
each active source's resource with a `loss` loses it (floored at 0) where v1 applies `longRestLoss`, before
the rest ends any effect, so Wild Surge's zeroing and `effect.expired` consequences see the reduced value. After
the effects ended, every resource whose `reset.per` is among the rest's periods is set to `reset.to`, else its
initial value, floored at 0 (v1 `max(minimumReset ?? 0, resetValue ?? initial)`: the converter writes it as `reset.to`,
`max(minimumReset, resetValue or the initial value)`, task RD3). A pool is written unclamped, as v1 writes
its resources, and the rest's resource sync clamps it to its maximum and group room; a local resource, which no
sync re-clamps, is clamped to its maximum when reset. Local resources of every source are reset (v1 also resets vaulted cards' resources); a shared
pool is reset once per key by its defining active source, else by the last inactive source sharing it. A
value that cannot be evaluated is left unchanged. A resource whose `reset.per` is `session` (v1 `session`) is not touched by a rest;
the host resets it at a new session, and a `scene` reset resource at a scene end and a new session (task RD3, "Resets and rest-coupled
state (RD3)" below).

### Shared and cross-source pools

Task N1 fixes how a resource that one source declares is read, spent or reset by another source (v1's global
`resources` map, for example Warlock Favor, Summoner circles and Assassin poison tokens), what becomes of character
pools that no source declares (`scars`, `permanentHp`), and how v1's external `@value` resource bindings are expressed.
No v2 source uses these structures until task N2 converts the v1 rows and task R makes converted sources live.

**Declarations.** Pools are shared and bound by an explicit pool ID, never by a feature, card or source name:

- A **sharing source** declares the pool's label, initial value, maximum, reset and group like any local resource and
  adds `pool: "<pool ID>"` (a local ID) to its `resource` step: `{type: "resource", id: "favor", label: "Favor",
  initial: 3, pool: "favor"}`. Its own `{resource: "favor"}`, `resources.favor` and `resource("favor")` reach the pool.
  A source shares a pool at most once.
- A **binding source** declares `{type: "bindPool", id: "<local ID>", pool: "<pool ID>", access: "read" | "write"}` in an
  unconditional passive rule, like the other declarations. The binding is a local resource ID of the binder: `{resource:
  "<id>"}` references in `spend`/`change`, `resources.<id>` and `resource("<id>")` all reach the pool. A `read` binding can
  only be read; `spend` or `change` through it is rejected by validation (`{resource}` references) and by the runtime
  (handles, for example one passed to a template). A source cannot bind a pool it shares, bind one pool twice, or reuse a
  resource ID.

**Storage and identity (v1 semantics).** A shared pool's value belongs to the character, not to a source: it lives in
the sheet's character-level `resources` map, the map v1 already reads and writes, under the pool's **key**. So v1 and v2
read and write the same value, saved v1 values keep their meaning with nothing to copy, and the saved shape is unchanged.

- The key is the pool ID, except for a Copycat borrowed card and its spells (`RuntimeSource.poolScope`, the legacy
  `Copycat/<card>/` prefix): a pool that the borrowed card or one of its spells shares is kept under
  `Copycat/<card>/<pool>`, as v1 prefixed only the resources the borrowed card itself declares; every other pool the
  borrowed card binds is the character's.
- Any number of active sources may share one pool, for example two copies of an item or two features: they share one
  value. The last active sharing source in v1's resource order **defines** the pool (label, initial value, maximum), as
  v1's `resourceDefinitions` keeps the last definition of an ID. Active sources and their order are exactly v1's: equipped
  armor, weapons, features (with companion training and effect features), heritage, loadout cards and an available
  borrowed card, items with quantity, then the borrowed card and its spells again, then active effects; a source listed
  twice takes its last position. Spells of owned cards are not active, as v1 reads no resources from them.
  `RuntimeSource.poolOrder` carries the position and `RuntimeSource.inactive` marks the rest.
- Reading returns the stored value; an absent (or `null`) value is the defining source's initial value. The stored value
  persists while no sharing source is active (v1 never deletes it), and reads keep returning it, but nothing can then
  change the pool: a change needs a definition for its maximum and fails with code `reference` and `Resource unavailable:
  no active v2 source shares the pool "<pool>"`, which is also the read failure when nothing is stored either.
- The runtime keeps the values in `WorkflowState.pools` (the sheet's finite `resources` values). Operations name the pool
  by key, `{resource: {actor, pool: "<key>"}}`, and only for the acting character; the host batch writes them into the
  sheet's `resources` map.
- **v1 readers see v2 values.** Because both use the same map, a v1 `@<pool>` value, `requiresResource`, `resourceEmpty`,
  `allResourceDice`, `tokenResource` or damage read after a v2 change sees the new value, in the browser and on the host.
  `syncResources` also stores the initial value of every pool an active v2 source defines that the sheet does not hold
  yet (`materializeSharedPools`), as v1 stores its own resources' initial values. A v1 *cost or change* of a pool that only
  a v2 source declares still has no v1 definition and reports `Resource unavailable: <id>`; and a v2 binding needs a v2
  sharing source, so a pool whose sharing sources are all v1 is unavailable to v2. N2 and R therefore convert a pool's
  sharing sources before or together with its v1 users of costs and changes.

**External `@value` bindings.** A v1 value `@<resource>` that names another source's resource (Ghost's
`@summoner-circle-3`) becomes a `read` binding plus an expression over it, for example `bindPool {id: "ghosts", pool:
"summoner-circle-3", access: "read"}` and `modify {stat: "evasion", value: {expr: "min(resources.ghosts, 1)"}}`. Passive
folds resolve it the same way, so a pool that cannot be read becomes that source's problem row.

**Ownerless pools: `scars` and `permanentHp` are core tracks.** Neither has a declaring source: core rules read them
(the Hope slot count, the HP healing floor, death-move eligibility, the sheet vitals), unrelated sources write them
(death moves, the Doomsday potion, scar healing), the host owns `permanentHp` (it rejects client changes) and the
Online Play sheet-state messages carry both. Giving either an owning source would duplicate a field the core already
owns. So both are core tracks, `{track: "scars"}` and `{track: "permanentHp"}`, kept as the existing first-class sheet
fields `scars` and `permanentHp` (no migration; absent or `null` reads as 0, as everywhere in the sheet code; any other
non-number leaves the track out of the actor snapshot, so reading it fails with `reference`, in the browser and on the host):

| Track | `marked` | `max` | Operations |
|---|---|---|---|
| `scars` | `scars` | the Hope total (`hope.total` as a whole number, 6 when it is not a number, as `DeathMoves.hopeTotal`; browser, host evaluator and batch alike) | `mark` adds scars, `clear` heals them, `set` assigns them. Each scar crosses out a Hope slot: the Hope maximum becomes `total - scars` and Hope above it is lost; healing a scar grants no Hope. |
| `permanentHp` | `permanentHp` | the HP slots | Only `mark`. Marking also marks that many HP, never beyond the slots. Permanent HP is never cleared. |

Neither pays a cost (`spend` is rejected), `gain` is rejected as for HP, and a cross-actor `target` is allowed as for
the other tracks. The browser runtime and the G1 host batch apply the same coupled Hope-slot and HP changes; the
`change` operation itself carries only the track's own before/after values. After any batch change of HP, permanent HP
or scars the host runs its death-state follow-up (`DeathMoves.sync`, the counterpart of v1's `syncDeathState`): the HP
floor holds, scars cross out Hope slots, and unconscious and spectral effects end (setting `spectralBlocked`) when the HP
they need is gone. Task RD4 runs the Doomsday Potion's rolls, healing floor and terminal outcomes on these tracks ([Death moves (RD4)](#death-moves-rd4)).

**Unusable saved values.** A value in the sheet's `resources` map that is present but neither a finite number nor `null`
(`null` is what a NaN saves as, and v1 reads it as absent) cannot be read. It is kept unchanged, and
`automationMigrationProblems` reports every v2 source that would read it: a source sharing that pool, or a source whose
local resource would be seeded from it while its record does not hold the value yet (`The saved value of "<key>" (<value>)
is not a number, so its resource "<id>" cannot use it. ...`). `sheetSources` and the host fold show that problem and do
not run the source, rather than run it from its initial value; binders then find no defining source and fail visibly.
Repairing the saved value clears the problem. Task B skipped such values silently.

**Host.** The Java validator (`AutomationValidator`) and the shared JSON Schema check `resource.pool`, `bindPool` and the
two tracks with the same paths and messages (shared conformance cases in `validation-conformance.json`). The host
evaluator reads `actor.tracks.scars` and `actor.tracks.permanentHp` (`HostActor`, read only when an expression reads
them; `evaluation-conformance.json`). `SourceAutomation.V2.declarations().bindings()` lists the bindings and
`Declaration.pool()` a step's pool. `PassiveStatFold` mirrors pool keys and namespaces, the active-source definition rule,
stored values and the unusable-value check (`host-stat-parity.json`). `SavedAutomationState` needs no change.
`AutomationBatch` accepts `{actor, pool}` resource references for the acting character and writes the sheet's `resources`
map; it applies the two tracks as above and rejects `spend` on them and any operation but `mark` on `permanentHp`. It also
marks HP, Stress and Armor upward on `change mark`, as the browser runtime does (before N1 it lowered them, so such
batches were rejected as inconsistent). The `pool` reference is an additive batch field: a host without it rejects the
batch with an actionable error, so `OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION` are unchanged.

**Host pool-write validation (task N2).** Before it applies a pool operation, the batch asks
`PassiveStatFold.poolWrite(key, runningSource)` (through `CharacterSheetRules.poolWrite`, with the session's disabled actors,
on the acting sheet as the batch has changed it so far):

- The batch's workflow source (`source.key`) must be a *runnable* v2 source of the acting character (`sheetSources` on the
  host: valid automation, valid saved state, no unusable saved value) that shares the key (`resource {pool}`) or, while it is
  active, binds it with `access: "write"`, resolved with the runtime's key rules (`resolvePool`, including the Copycat
  `Copycat/<card>/` namespace). A v1-owned key, a key the workflow source does not declare, a read-only binding, a binding of
  an inactive source (a vault card) and a borrowed-card namespace the character does not have are rejected (400, "The
  workflow's v2 source does not share the pool ... or bind it with write access while active.").
- An active source must define the pool (the last active sharer in v1's resource order), else the change is rejected as
  `Resource unavailable`, as the runtime fails it.
- The current value is the saved number; an absent or `null` value is the definition's initial value, evaluated on the host
  (the client's `before` is no longer trusted); a saved value that is not a number rejects and is kept. `before` must equal
  the current value (409 otherwise).
- Results are whole numbers from 0 to the pool's capacity: the definition's maximum, lowered by its group's remaining
  `groupMax` room (every other member of that `group` in the resources map, v1-defined ones included, each key once,
  by its saved value, absent counting 0, as v1 `resourceGroupRoom`). A gain sets
  `min(capacity, before + n)` (so, as in v1, it lowers a value above the capacity), `set` above the capacity rejects, and
  any other result above it may only fall.

Pool expressions (initial value, maximum, `groupMax`) are evaluated in the host evaluation subset with the host's derived
totals; one that cannot be evaluated rejects the batch with the evaluation message.

**Group caps and re-clamping (task N2).** The runtime enforces `groupMax` exactly as v1 `resourceGroupRoom`: a resource's
capacity is its maximum and the group maximum minus what the other members hold. A shared pool's members are every other key
of the character's resources map that an active v2 source (as a shared pool) or a v1 source (`RuntimeContext.legacyResources`,
built from v1 `resourceDefinitions`) defines in the same `group`, each key once (a pool shared by several sources, or also
defined by a v1 source, is one member; the v2 definition gives its group), by its stored value, absent counting 0; every
resource with the edited key is excluded. A local resource's members are its own source's local resources of that group. A gain sets `min(capacity, before + n)`, as v1's `runAction` does, so a value above its
capacity is lowered. `materializeSharedPools`, which v1's `syncResources` calls, also re-clamps every key a v1 or an active v2
source defines, as v1 `syncResources` would with all of them: the stored (or initial) value is clamped to 0 and the current maximum, then
to the room its group has left, in v1's `resourceDefinitions` order: a pool keeps the position where its ID was first
declared (source order, then declaration order) and takes its last definition's values. Only members that declare a `groupMax`
take part in this sequential pass, as in v1. A pool whose values cannot be evaluated is left as it is. A key defined by both
v1 and v2 takes the v2 definition's values. The host batch computes the same room (`PassiveStatFold.poolWrite`). Transitional: v1's own
`resourceGroupRoom` and `summonLimits` count only v1-defined members, so on a mixed sheet a v1 dialog can offer more than
the group allows until the v2 re-clamp (the next `syncResources`) lowers it; this ends when the group's v1 sources convert.

**Gold is a core track (task N2).** Gold has no declaring source either: it is the sheet's first-class `gold` field (coins),
edited on the sheet, transferred between characters and imported from Demiplane by code-owned paths, and v1 already reads it
as a core value (costs, `amountAvailable`), never from the `resources` map. Giving it an owning source would duplicate a
core field, so it is the core track `{track: "gold"}`, read as `actor.tracks.gold.current` (no maximum; absent or `null`
reads 0, any other non-number leaves it out of the snapshot so a read fails with `reference`, as for scars). Like Hope it
holds an amount: `spend`, `gain`, `clear` and `set` apply, `mark` is rejected (validation, runtime, batch). The batch
writes the sheet's `gold` field as a whole number from 0 to 1000000000. Costs read "10 gold coins"; a short gold cost
blocks with v1's "Not enough gold (<n> coins needed)". Minor differences, each with a test: with 1-9 coins v1 opens the
gold roll's amount dialog with its button disabled, while v2 disables the action button ("Not enough gold"); v1 accepts
fractional saved gold, while the host batch keeps tracks whole and rejects a change of it. The browser validator, JSON Schema, Java validator, host evaluator
(`HostActor`) and batch carry it, with shared cases in `validation-conformance.json` and `evaluation-conformance.json`.

**Conversion (task N2).** v1 keeps every custom resource in one character map keyed by ID, so the converter maps each v1
`resources` declaration to a shared pool of that ID (`resource {..., pool: <id>}`) and every other ID a source uses to a pool
binding of the same local ID (`bindPool {id, pool: id}`, one passive rule `pool-bindings`): `write` when the source spends
or changes it (a cost, a step, a quantity or resource-roll cost), else `read` (`@<id>` values, `requiresResource`,
`resourceEmpty`, `report.resource`, `allResourceDice`, `matchResource`, amount availability). `scars` and `permanentHp` in
action steps become the core tracks (v1's `gain` and `mark` both mark them; `clear` heals scars; clearing permanent HP, which
v1 ignores, and `amount: "all"`, which v1 reads as 0, reject). A `gold` cost and a gold `resourceRoll` use the gold track; the
roll asks for "Handfuls of gold to spend" (at most the whole coins / 10), sends that many dice named "handfuls of gold" and
pays 10 coins per handful. A `@hp`-style value naming a core track (which v1 reads from the resources map) and IDs that
differ only in case reject. Reports keep v1's wording for the new tracks ("gained 1 scar", "healed 1 scar", "permanently
lost 1 HP slot"). Known divergences: a read of a pool that is neither stored nor defined by an active source fails visibly,
where v1 read 0 (no maintained entry reads such a pool: every binder's pool is declared by a feature the same class always
has); an external `@value` binds the exact ID, where v1 also matched a stored key case-insensitively.

**Roll-option selector identity (task N2).** The roll owner tags each applied roll option of a card, item or active effect,
v1 or v2, as `option:<legacy source key>[:roll:<option ID>]:<option ID>`: the legacy usage key of the source (`card:<name>`,
`card:Copycat/<name>`, `item:<name>`, `effect:<effect instance ID>`), `:roll:<option ID>` when the option has its own uses,
and the option ID, which is the v1 option `id` and the converted rule's `presentation.optionId`. A v1 trigger selector of a
card or item form (Signature Move's `option:card:Signature Move:signature`) converts to `on: "source:option:..."`, which
matches a roll carrying exactly that tag, as v1's `targets.includes(on)` does; the option keeps its identity because the
converter keeps `presentation.optionId`. A borrowed card's selectors are namespaced like their v1 form: Copycat's
`prepareBorrowedCard` (browser) and `CopycatCards.prepare` (host) rewrite the selector after `source:` exactly as they
rewrite the v1 string (`option:card:X:` to `option:card:Copycat/X:`, likewise `card:` and `featureAction:` tags). Selectors
for feature options (never tagged), effect options (the effect instance ID exists only at run time, so no catalog can name
it) and a `:roll:` part that names another option reject.

**Editable state fields (task N2).** `presentation.stateFields: [{state, label}]` on a source's automation shows each named
number state (declared, optional or not, at most once) as an editable whole-number field on the source row, after its
actions, shaped like v1's card number fields (`label.state-field` with an `input.state-field-input`). A blank value clears an
optional state; any other value that is not a whole number shows "Enter a whole number or leave the <label> blank." (or
"Enter a whole number.") and changes nothing. An edit commits through the ordinary commit path as a one-step rule of the
source (`stateFieldEdit`, rule ID `state-field`, the probe's pattern): a `setState` of the number, or `setState {clear: true}`;
it logs no report, as v1's fields do not. Read-only sheets disable the field. The batch operation is `setState {source, state,
value}` or `setState {source, state, clear: true}` (additive; the host removes the saved value). The host accepts a state write
only on the batch's workflow source, which must be a runnable v2 source declaring that state (`PassiveStatFold.stateWrite`,
the same running-source shape as pool writes): `clear` only on an optional state, and a value of the declared type. The
rule ID `state-field` is reserved (both validators reject it in a catalog). The browser and Java
validators check the declarations, `clear` and the fields with the same messages (`validation-conformance.json`); the host
fold reads an optional state as an optional value (`OptionalStateTest`).

**Banish (task N2).** v1 `Automation.banishDifficulty` (the editable "Banish difficulty" number of a domain card, cleared by a
blank value) converts to the optional number state `banishDifficulty` and the state field "Banish difficulty"; the saved card
field migrates into the state (task B's mapping). v1 `RollTrigger.banishDifficulty` (a chat button the host ran: Spellcast-total
d20s, the highest stored on the card, "Banish difficulty: N.") converts to a self after-roll trigger: `require
actor.stats.spellcast >= 1` ("Banish requires a positive Spellcast trait to roll d20s."), a `roll` of that many d20s, a `forEach`
collecting the faces, `setState banishDifficulty` to the highest and a report. A trigger without the state on the same source
rejects. The trigger's parity is pinned by the shared fixture `banish-parity.json`, asserted against the real v1 host branch
(`OnlineSessionServerTest.banishHostRollMatchesTheSharedParityFixture`) and the v2 run's batch (`n2-banish-parity.test.ts`):
faces, stored difficulty, report and errors. Minor differences, each tested: above the host's `online.maxDice` (default 100)
v1 refuses the roll while v2 rolls up to its own limit of 1000 dice; v2 rolls in the browser under the G1 roll trust boundary
and disables the button with v1's error instead of failing on click, and the field's error names its label ("the banish
difficulty" for v1's "the difficulty"). Task I3 adds choice fields: a state field may name an `enum` state (optional or not), shown as a
select of its values after a blank "Choose your <label>" prompt (choosing the prompt changes nothing), and `once: true` (an optional
state only, else validation code `state`) shows the field as the read-only line "<label>: <value>" once the state holds a value.
The edit commits `setState` of the chosen value; the host checks it against the enum. On the host, `handleFeature` reads the source through `SourceAutomation` (G2a's port) and refuses a
v2 source explicitly (its actions apply through the batch), so the v1 Banish roll runs only for v1 copies;
`CopycatCards.preserveSave` lets a player edit a copied card's difficulty field only for a v1 copy (a v2 copy keeps it in its
saved state); the copied card's field itself is card data and is kept for both.

### Expression grammar, values and bounds

A literal string is always data. An expression is exactly `{expr: "<expression>"}`.
The parser produces an AST and checks types/references. `web/src/automation-v2/evaluate.ts`
interprets that AST directly; there is no JavaScript `eval`, `Function` or other dynamic code.
The grammar, in descending precedence, is:

```text
expression  = or ["?" expression ":" expression]
or          = and {"||" and}
and         = equality {"&&" equality}
equality    = comparison {("==" | "!=") comparison}
comparison  = sum {("<" | "<=" | ">" | ">=") sum}
sum         = product {("+" | "-") product}
product     = unary {("*" | "/" | "%") unary}
unary       = ("!" | "+" | "-") unary | primary
primary     = number | JSON-string | "true" | "false"
            | reference | name "(" [expression {"," expression}] ")"
            | "(" expression ")"
reference   = name {"." name | "[" JSON-string "]"}
```

Names use ASCII letters/underscores followed by letters/digits/underscores. Numbers use JSON decimal/
exponent syntax, with signs supplied by unary operators. Strings use JSON quoting/escapes.
No arbitrary function/property calls, JavaScript, assignment, object construction, computed indexes,
implicit coercion, null/undefined or prototype access are allowed. Arithmetic/comparisons require
numbers, logical operations require booleans, and conditional alternatives must have compatible types.
Literal division by zero is invalid. Evaluators must also reject nonfinite results, division by zero
and invalid dynamically calculated ranges instead of returning zero or another fallback.

Allowlisted context:

- `actor`: `id`, `name`, `level`, `tier`, `hasSpellcast` (the character has a Spellcast trait, whatever its value);
  `base.{proficiency,spellcast,traits.<Trait>}` versus
  derived `stats.{proficiency,spellcast,evasion,armorScore,majorThreshold,severeThreshold,traits.<Trait>}`;
  `tracks.{hp,stress,armor,scars,permanentHp}.{marked,max,available}` and `tracks.hope.{current,max}`.
  `scars.max` is the Hope total before scars and `permanentHp.max` the HP slots (see
  [Shared and cross-source pools](#shared-and-cross-source-pools)); a snapshot without these two tracks fails a read
  of them with `reference` instead of reading 0. `resources` includes the source's pool bindings and shared resources,
  which read the character-level pool value.
- `source.{id,name,category}`, `gm.fear`, declared `resources.<id>` (or `resources["hyphenated-id"]`),
  `params.<name>`, earlier `results.<name>`, and current `locals.<name>`.
- Roll triggers provide `event.roll.{kind,tags,weapon,magic}` and the producer-supplied identity
  fields `event.roll.{weaponName,weaponRange,ownWeapon,damageSource,spellCard,spellDomain,attackOutcome}`. After-roll contexts and `roll` outputs
  also expose `total`, `hasDuality`, `hope`, `fear`, `critical`, `outcome`, `successKnown`, `success`,
  `difficulty`, bounded `dice[] {face,sides,kept,source,pool}` and `faces` (every `dice[].face` in order, kept and dropped). Unknown success is not failure:
  use `successKnown` to distinguish it. Unavailable difficulty is represented by `successKnown: false`,
  `difficulty: 0`, `success: false`. Non-Duality results additionally have `hasDuality: false`,
  zero Hope/Fear, `critical: false` and `outcome: ""`; these are explicit tagged-record values, not
  invented Duality dice.
- Roll identity is supplied by the event producer (the roll owner), never inferred from catalog IDs,
  tags or prose:
  - `weapon`: a weapon is selected for the roll (own, companion, feature or spell weapon profile).
  - `weaponName`: the selected weapon's display name, matched exactly (case-sensitive).
  - `weaponRange`: its effective range after any weapon profile (for example a Versatile alternate
    profile) is applied; `""` if the effective profile has no range. Compare case-insensitively with
    `lower(...)`.
  - `ownWeapon`: the selected weapon is one of the actor's own active weapons, including effect
    replacements; `false` for companion, feature and spell weapon profiles.
  - `damageSource`: the display name of the feature, card or item whose damage roll this is.
  - `spellCard`/`spellDomain`: the stable catalog ID and domain of the active domain card whose
    spellcast or spell damage produced the roll. Both are set or both are empty.
  - `magic`: the tags include `magicdamage` or `spelldamage`, or `ownWeapon` is true and the selected
    weapon's effective damage type is magic. A companion's magic damage does not make `magic` true.

  The six identity fields are optional on input and default to `""`/`false`. A present field must
  have its declared type. A roll with `weapon: false` must not supply a weapon name, range or
  `ownWeapon: true`, and a half-set `spellCard`/`spellDomain` pair is rejected.
- The rest events (`rest.started`, `rest.move`, `rest.completed`, `rest.ended`) provide `event.rest.kind` and `event.rest.start.{hp,stress,armor,hope}`
  (task RD1); damage events provide
  `event.damage.{amount,severity,markedHp,type}`. `candidate` exists only in target filters,
  and `die` only in dice-edit predicates/value expressions. Additional event scopes include
  `rest.move` (`event.rest.move`, `event.rest.ally`), `damage.dealt` (`event.damage.amount/type`), `hp.marked`
  (`event.marked.{count,damage,stress}`, see [Effect lifecycle](#effect-lifecycle-g3a)), `action.used`, `attack.made` and effect lifecycle events. Unavailable
  contexts are validation errors.

Functions are `min`/`max` (2-16 numbers), `floor`/`ceil`/`abs` (one number), `clamp` (three numbers),
`count(array)`, `contains(array, element)`, `sum(number[])`, `minOf(number[], fallback)`,
`maxOf(number[], fallback)`, `highest(number[], n)` (task Z3: the `n` largest numbers, largest first, equal numbers in their order; all of
them when `n` is larger; `n` a whole number, at least 0), `anyOf(boolean[])`, `allOf(boolean[])`, `first(array)`, `at(array,index)`,
`present(optional)`, `coalesce(optional,fallback)`, `entityStat(entity,key)`, `equipped(kind,id)`,
`hasCard(id)`, `inLoadout(id)`, `hasFeature(name)`, `hasSheetFeature(name)` (only the sheet's own feature list: no heritage, companion training or effect-granted feature), `hasEffect(key[, includeProtected])` (`false` ignores DM-managed effects; default `true`), `loadoutCount(domain)`,
`cardCount(domain)`, `hasPool(id)` (task G3h: an active source defines the character pool `id`, a v1 resource definition or an active v2 shared pool; core tracks are never pools), `weaponDie(slot)` and `lower(string)` (locale-independent lowercase, for case-insensitive comparisons).
`weaponDie("primary" | "secondary")` is the number of sides of the first damage die of the active weapon in that slot (replacement weapons of effects included), or 0 when the slot is empty or its damage has no die; the slot must be a literal.
Task I7: `weaponName(slot)` and `weaponRange(slot)` are the name and the saved range text of that same weapon, as optional
strings (absent while the slot is empty; the slot is a literal as for `weaponDie`). `hasEffectTag(tag)` is true while the actor
holds an effect carrying the tag (`Effect.tags`, see [Effect tags and weapon expressions (I7)](#effect-tags-and-weapon-expressions-i7)).
Task I6: `ancestries()` and `ancestryFeatures(ancestry)` list the served ancestry catalog for `choose.optionsFrom`, and `character` also has
`ancestry` and the optional `ancestryFeature` ([I6: ancestry choice](#i6-ancestry-choice)).
Task J2: `companionAvailable()` and `companionTraining(id)` read the companion lifecycle ([Companion lifecycle (J2)](#companion-lifecycle-j2)).
`optionTag("<option ID>")` (task G2e) is the `option:` roll tag the roll owner writes for one of the running source's own
before-roll options (its `presentation.optionId`, a literal): `option:<legacy key>[:roll:<id>]:<id>`, as in the roll's tags
and `event.roll.dice[].option`. The run fails (`reference`) where no roll owner supplies the tag. It is outside the host
evaluation subset. Each `event.roll.dice[]` entry has `option` (task G2e): the tag of the roll option whose contribution rolled
the die, `""` for every other die. Task I4b adds `resource` (the pool named by the "Dice resource" note of the die's breakdown entry,
`""` otherwise) and `index` (the die's position in its roll's `dice`; computed when the expression reads it, not part of roll data).
`equipped` accepts `weapons`, `armor` or `items` and either one argument
(`equipped("armor")` tests whether any armor is active) or a stable catalog ID as a second argument
(`equipped("weapons", "catalog-id")`). Card/equipment IDs are optionally checked against supplied catalog ID sets.
`state`, `entities`,
`modes` and `character.{class,subclass,ancestries,community}` expose declared persisted data and
stable character identity. Feature/effect tests are explicit data references, never prose inference
or feature-name switches. Domain counts are case-insensitive: loadout-only (including the source when
applicable) versus loadout plus vault. `track("...")` and `resource("...")` require known literal keys
and return handles; the latter requires a declaration in the current source.

Structural and execution bounds are enforced by the shared JSON Schema and the v2 parser/validator
in `web/src/automation-v2/`. The exported workflow ceilings are `MAX_EXPANDED_STEPS` and
`MAX_WORKFLOW_DEPTH` in `validate.ts`; other parser, JSON-size, collection and field bounds are
implemented alongside their validation logic. Boundary tests are the executable source for exact
numeric ceilings. When changing a bound, update its enforcing code/schema and tests together, then
update this reference if the supported input contract changes. Runtime handlers must enforce the same
execution ceilings; static validation cannot evaluate parameter-dependent values.

`choose` may use explicit `options` or a bounded `optionsFrom` collection with expressions for each
ID, label and optional condition. `choose`, `selectTargets`, `selectEntities` and `requestAmount`
accept expression-valued bounds only when a finite `maxLimit` is supplied.

### Host evaluation subset

The Online Play host evaluates expressions in Java (`dmmt.online.automation.HostEvaluator`, task P2) for rule
conditions, passive `modify`/`grant` values, spend amounts and interaction bounds. It never recalculates rolls (see
the transaction boundary in `AUTOMATION_V2.md`), so it supports a subset of the language:

- All literals and operators (`!`, unary `-`/`+`, `&&`, `||`, `==`, `!=`, `+`, `-`, `*`, `/`, `%`, `<`, `<=`, `>`,
  `>=`, `?:`) and the functions `min`, `max`, `floor`, `ceil`, `abs`, `clamp`, `lower`, `count`, `contains`, `sum`,
  `anyOf`, `allOf`, `minOf`, `maxOf`, `highest` (task Z3), `first`, `at`, `present`, `coalesce` and the sheet queries `hasFeature`, `hasSheetFeature`,
  `hasEffect`, `hasCard`, `inLoadout`, `equipped`, `weaponDie`, `loadoutCount`, `cardCount`, `hasPool` (task G3h, `PassiveStatFold.poolKeys`),
  `hasEffectTag`, `weaponName` and `weaponRange` (task I7, `SheetQueries`), `companionAvailable` and `companionTraining` (task J2).
  Task I6's `ancestries` and `ancestryFeatures` are outside the subset (`unsupported`): only the sheet's choices read them.
- The roots `actor` (field reads only), `source`, `gm`, `character`, `params`, `resources`, `state`, `modes`,
  `results` and `locals`. Values are numbers, booleans, strings, arrays, records and optionals; the caller supplies
  every root except `actor`, whose read model (`HostActor`) takes the derived `stats` from the caller.
- `actor.tracks` includes the core pools `scars` and `permanentHp` (task N1) and the companion's `companionStress` (task J2). `PassiveStatFold`'s `resources` root
  includes a source's pool bindings and shared resources, read from the sheet's `resources` map as in the browser; other
  host callers supply `resources` themselves (see
  [Shared and cross-source pools](#shared-and-cross-source-pools)).
- Task R2 closed the subset gaps P3 left: `track` and `resource` return resource handles (field `id`, compared by
  identity), `entityStat` and the `entities` root read the running source's saved entities (`PassiveStatFold` lists the
  kinds the source creates), `optionTag` fails with `evaluate.ts`'s own `reference` error (the host is never a roll
  owner), and `event`, `candidate` and `die` are ordinary roots: where the caller supplies none (a passive rule has no
  event) the read fails as an unavailable `reference`, exactly as in the browser. `actor.stats.evasion`, `armorScore`,
  `majorThreshold` and `severeThreshold` are computed with the browser's rules (`BrowserStatRules`, below).
- Outside the subset: only a bare `actor` handle (actor handles are read through their fields). The check is static
  over the whole expression, including branches that would not run, and fails with code `unsupported` and the
  construct's column before evaluation starts; for step data every `{expr}` in the value is checked before any of it
  is evaluated. Unknown functions and roots are not subset decisions; they fail as in TypeScript (`function`, `reference`).
- Caller-supplied roots are normalized when the environment is built (`HostEnv.of`) or a root is read: boxed
  integers become doubles, maps become records, and any other type (including null, and JSON null at any depth)
  fails with a `value` error rather than being coerced. A sheet environment (`HostEnv.forSheet`) reads nothing when
  it is built: the actor, queries and roots are built on first read, so malformed sheet data fails only the
  expression that reads it, as that expression's `value` diagnostic. Sheet environments require the session's
  disabled-actor IDs, the same set the browser passes to `setDisabledCopycatSources`.

Inside the subset the results, error codes and messages equal `evaluate.ts`: JavaScript double arithmetic (no integer
type, real division, `%` with the dividend's sign, `-0` normalized only where `evaluate.ts` does, numbers in
messages formatted as JavaScript's `Number#toString`), short-circuit
`&&`/`||`/`?:`, no coercion, and the same `type`, `reference`, `number`, `range`, `arity`, `value`, `limit`,
`function` and `expression` failures. Sheet queries come from `SheetQueries`, which reads the saved sheet like
`contextFor` in `dispatch.ts` (`weaponDie` is the first die of the active, or effect replacement, weapon in the
slot, or 0); malformed sheet fields that the browser code would crash on fail with `value`. The shared fixture
`src/test/resources/daggerheart/automation-v2/evaluation-conformance.json` is run by both
`evaluation-conformance.test.ts` and `EvaluationConformanceTest`; `evaluation-coverage.test.ts` requires every
`evaluate.ts` function, operator and error code to be classified and covered by a shared case.

**Host stat totals (task P3).** `CharacterSheetRules` computes the host's trait totals (including Spellcast),
Proficiency and loadout capacity as the sheet's base value, plus the v1 `modifiers` read by the host's existing rules,
plus the v2 passive `modify`/`grant` operations folded by `dmmt.online.automation.PassiveStatFold`. The fold mirrors
O1: the browser's active-source walk (`namedSources`, with companion training, effect features and the borrowed card
of disabled actors excluded), its source instances, validation and saved-state checks (`sheetSources`), the
synchronous passive step runner (`collectPassiveStats`), the whole-number rule and the order-independent cycle
handling of `passiveFoldSession`, with the same problem messages. `actor.stats` reads these totals lazily. Task R2 adds
Evasion, Armor Score and the damage thresholds (`dmmt.online.BrowserStatRules`, a port of `derivedStat` with the
browser's v1 rules: `namedSources`, `modifierActive`, `modifierValue`, `evalValue`, `unarmoredBase`), which had no host
value before, so v2 modifiers can read them; `host-stat-parity.json` pins them (`derived`) for every case. A source
that cannot be evaluated contributes nothing to totals other modifiers read, as in the browser, but a total the
server requests (or the save check's capacity, when it is exceeded) fails with the source's problem instead of
returning a partial value. P3 left the host's own v1 rules in place, which differed from the browser's v1 engine for
some modifier forms (`hopeMin`, `requiresArmor`, `armorFull`, marked HP/Stress values, `min`/`max`, `@hope` and
`@total_*` values, companion training, disabled source actors, conditional capacity bonuses, a Proficiency floor of 0).
R2's v1 fold fix replaced them with `BrowserStatRules`, so v1, v2 and mixed totals all equal the browser's: Proficiency is
`derivedStat(c, 'proficiency')` (at least 1), except the unfloored Proficiency (`unflooredProficiency`, at least 0; v1
Deathrun's `deathrunProficiency`, which `outgoingDamage minimumProficiency: 0` reads since task H1), and a trait's
modifiers count even without a row of that name. The shared fixture `host-stat-parity.json` (v1-only, all-v2 and mixed
sheets converted with `convert-v1.ts`, plus problem cases) is asserted by `p3-host-stat-parity.test.ts` and
`CharacterSheetRulesParityTest`; a case's `host` block would record a reviewed host outcome where the host differs, and
none does.

### Host automation accessor

Task P4 adds `dmmt.online.automation.SourceAutomation`, the one accessor through which Online Play host code reads a
source's automation. A host read of a v1 field is ported (acceptance criterion 7) by routing it through this
accessor and adding the v2 branch beside the unchanged v1 branch; tasks F3, G2, G3 and later port their own fields
this way, and R2 ports A2's fields.

**Which copy.** Host code identifies a source in one of two ways, and each keeps its existing copy rule:

| Read | Source identified by | Copy read | Accessor |
|---|---|---|---|
| Sheet scope: stat totals, save checks (`CharacterSheetRules`, `PassiveStatFold`) | the row, effect instance or borrowed card the sheet walk visits | the stored copy, which hydration refreshes from the catalog (`CatalogSheets`, and since R2 `preferCatalogCopies`: the catalog copy replaces any differing stored copy of an indexed source when either is v2) | `SourceAutomation.of(row.automation)`; a v1 effect instance passes the effect object, whose `EffectDef` fields sit on it |
| Action scope: actions, roll triggers, uses, reloading (`OnlineSessionServer.catalogAutomation`) | the legacy usage key (`feat:`, `card:`, `weapon:`, `armor:`, `item:<name>`, `card:<card>/<spell>`) and the source's name | the catalog copy when the catalog indexes that name, else the stored copy (Copycat's borrowed card and effects always use the stored copy) | `SourceAutomation.resolve(catalogCopy, storedCopy)` |

The catalog index keeps v2 blocks (P1), so a source migrated to v2 in the catalog wins over a stale v1 copy on the
sheet. Pass `catalogAutomation(key, name, null)` as `catalogCopy`: with a `null` fallback it returns null exactly
when the stored copy is used (no compendium folder, a Copycat key, or a name the catalog does not index), and `resolve`
then reads the stored copy. Since R2 a category catalog file (one `refresh` reads) that cannot be read fails the request
with a visible error instead of falling back, since it may hold a newer (v2) copy; other unreadable `*.json` files keep
the pre-R2 fallback. Death moves keep their pre-R2 rule (with a compendium folder, only the catalog copy by name).
A v2 weapon source that cannot run contributes no reload check, profiles or damage pools, as `collectPassive` drops it. Passing the stored copy as the fallback instead would
give the same automation but report `origin() == CATALOG` for what is really the stored copy. The accessor never falls back from a v2 copy to a v1 copy and never converts: v2 state is keyed by the source
instance key (see [Persisted automation state](#persisted-automation-state)), which the caller derives as before.

**R2 ports.** `OnlineSessionServer.sourceAutomation(key, name, stored)` is the action-scope accessor. Since task M3 the host
reads no v1 automation: the v1 feature-action path (`handleFeature`, including `check` and `advanceEffect`), the v1 card
roll options, roll rewards, help, rest, mitigation, period-reset and stat-fold reads are gone. A source still in v1 form
fails visibly: `requireCurrent(name)` throws `IllegalArgumentException` with `legacyProblem(name)` (a rejected request or
batch), the stat fold reports it as a problem of every stat (`PassiveStatFold.contributions`), and `HostCatalog` logs the
v1 sources of each catalog file at load. The one-time conversions stay: DM effects on hydration (`DmCustomEffects
.migrateStored`), Customize copies (`CatalogFiles.convertCopies`), rows that take a v2 catalog copy (`preferCatalogCopies`,
`CatalogSheets`) and paired weapon rows holding only the catalog light (`PairedEquipment`). Converted
fields the host itself acts on read their v2 form through `HostWeaponRules` and `PassiveStatFold.passiveOperations`
(`collectPassive`'s passive operations of the sheet's runnable sources): `reloading`, `alternateProfiles`
(`weaponProfile`, also in `RollIdentity`), the weapon and effect damage pools (`damageRules`, as `passiveDamagePools`
adds them) and a weapon's `damageDie` options (`outgoingDamage`). The half-Proficiency weapon-damage request names its
selected v2 options in `weaponDamage.v2Options` (`[{source, rule}]`), whose `outgoingDamage` settings the host adds.

**The view.** `version()` is `V1` (an automation object without `rules`, including `{}`), `V2` (an object with
`rules`) or `NONE` (absent, null or any other non-object value), and `origin()` says whether the stored or the
catalog copy was read. `NONE` is host-only: TypeScript's `automationKind` calls every non-object `'v1'`, so a port
must not read `NONE` as "TypeScript says v1". Like the host's v1 reads before P4, a `NONE` source has no automation
to read; catalog validation rejects a non-object `automation`.

- Task M3: there is no v1 view. `isLegacy()` is true for a `V1` source with at least one field (`{}` carries nothing),
  `requireCurrent(name)` throws for it, and `legacyProblem(name)` is the message.
- `validate(category, name)` validates a v2 source as a single-entry catalog of the source's category and returns the
  validated `V2` view or the problem text (up to five `<path>: <message>` diagnostics). `v2(category, name)` returns
  the view or throws `IllegalArgumentException` naming the source. Catalog validation only logs problems at load,
  so host code must validate a v2 source before reading it. Both throw for a source that is not v2.
- `V2.rules()` and `V2.rules(triggerType)` return the rules with their `/rules/<index>` pointers; `V2.steps(triggerType,
  stepType)` returns matching top-level steps with their pointers; `V2.declarations()` returns the declared resources,
  counters and state (top-level steps of unconditional passive rules) and the `setMode` groups, and `V2.resources()`
  the resources alone.
- `SourceAutomation.environment(sheet, actorId, stats, disabledActors, roots)` builds a `HostEnv.forSheet`. The
  disabled-actor set is required: on the host it is `CharacterSheetRules.disabledActors(campaign)`. `evaluate(value,
  env)` evaluates a step value in the [host evaluation subset](#host-evaluation-subset), and `applies(rule, env)`
  evaluates a rule's condition. Evaluation failures, including `unsupported` constructs, throw `EvaluationException`;
  report them with the step's pointer instead of substituting a value.

`PassiveStatFold` validates and reads v2 rules and declarations through the view; since task M3 the host totals
(`BrowserStatRules`) read no v1 `modifiers`.

**Worked example: porting `reloading`.** v1 `automation.reloading: {dice: "1d6", fail: 1}` converts to a passive
rule step `{type: "reloading", dice: {count: 1, sides: 6}, fail: 1}` (`fail` is an integer literal; the dice counts
may be expressions). The host reads it in `OnlineSessionServer.applyReloading(sheet, roll)`:

```java
// Before: v1 only.
JsonNode reloading = catalogAutomation("weapon:" + weaponName, weaponName, weapon.path("automation")).path("reloading");
if (!reloading.isObject()) return false;
DiceRoller.Result check = DiceRoller.roll(reloading.path("dice").asText("1d6"), config.maxDice(), diceRandom);
int fail = reloading.path("fail").asInt(1);

// After: the same copy rule, then one read for both versions.
SourceAutomation automation = SourceAutomation.resolve(
        catalogAutomation("weapon:" + weaponName, weaponName, null), weapon.path("automation"));
HostEnv env = SourceAutomation.environment(sheet, actorId, stats, CharacterSheetRules.disabledActors(campaign),
        Map.of("gm", Map.of("fear", campaign.getFear())));
Reloading reloading = reloading(automation, weaponName, env);
if (reloading == null) return false;
DiceRoller.Result check = DiceRoller.roll(reloading.dice(), config.maxDice(), diceRandom);
int fail = reloading.fail();
```

`reloading(automation, weaponName, env)` is in `src/test/java/dmmt/online/automation/ReloadingPortExampleTest.java`,
which compiles it against the real API and tests it. A v1 source fails visibly (`requireCurrent`, task M3). It calls
`v2("weapons", weaponName)`, so an invalid v2 source fails naming the weapon. It then takes the first `reloading`
step of a passive rule that `applies(rule, env)`, and evaluates the dice counts with `evaluate(value, env)`. A whole
number is required. An `EvaluationException` from a condition or a value becomes an `IllegalArgumentException`
naming the weapon and the pointer (`/rules/0/condition`, `/rules/0/steps/0/dice/sides`). `applyReloading`'s caller
reports it as the request's error, as it already does for "is unloaded".

`applyReloading` has no actor, stats or campaign today. The port passes the rolling actor's ID and the session's
`campaign` down from its caller. It also needs a `HostActor.Stats` for `actor.stats`; `CharacterSheetRules.Totals`
is private, so the port adds a package-level way to get one. These three names are illustrative until then.

### Runtime

Task C's runtime lives in `web/src/automation-v2/`. It has no wire or `RemoteCompatibility` change.
The sheet view and roll dialog call it through [Sheet UI surfaces](#sheet-ui-surfaces); no Online Play
host or DM Link path does.

- `evaluate.ts` interprets parsed expressions over typed runtime values (numbers, strings, booleans,
  arrays, records, `absent` optionals and opaque actor/resource/effect/entity/roll handles). Handles
  compare by identity only. Type mismatches, missing references, division by zero, nonfinite results,
  invalid `clamp` ranges and collections over the shared item cap fail with an `EvaluationError`; no
  value is coerced or defaulted.
- `runtime.ts` runs one rule as a staged transaction: `runRule(ctx, source, ruleId, event?)` copies
  `ctx.state` (`actors`, `fear`, the acting character's `automationState.sources` and inventory
  `quantities`), checks the event data and condition, executes steps in order, and returns
  `completed {state, operations, reports, results}`, `skipped {reason}` (false condition),
  `cancelled {path}` or `failed {diagnostics}`. The caller's state is never mutated; only a completed
  result carries state for its owner to commit. `operations` is an ordered JSON log (`spend`, `change`,
  `use`, `setState`, `applyEffect`, `removeEffect`, `roll`, `modify`, `rollModifier`, …) for UI/host
  consumers; legacy-flagged mirror records are never written.
- Named outputs are visible to later steps in the same scope only. Branch and `forEach` bodies do not
  leak `results` outward; `forEach` returns data only through `collect`/`as`. A template call sees its
  `params`, `actor`, `source`, `gm` and its own `results`, never the caller's results, locals,
  resources or state. Rule-level `resources`/`state` read the staged values of the running source.
- Event data must match the trigger exactly: roll rules require `{roll}` (roll context before a roll,
  validated roll data after it); `event` triggers require the fields of their documented scope;
  other triggers reject non-empty event data. `rollMatches`, `eventRules`, `availableActions`,
  `ruleCondition`, `collectPassive` (passive operations, no interactions) and `watchTransitions`
  (`enter`/`exit` edges between two contexts) let callers select rules without running them.
- Handlers are application code registered by ID as `{signature, run(args, api)}`; arguments are
  checked against the signature before the call and the returned value against its output type. The
  `api` can append operations and must charge extra work through `api.consume(n)`.
- Interactions (`choose`, `selectTargets`, `selectEntities`, `requestAmount`, `requestRoll`) are
  supplied by the caller. A missing provider fails the step; returning `CANCELLED` cancels the whole
  run without state. Answers are validated against the request (known distinct IDs, count/amount
  within bounds, documented roll data). `requestRoll` and `requestDamage` also receive a `NestedRuns`
  handle while they wait (task F1): `state()` is a copy of the run's staged state, and `join(state,
  operations)` makes completed runs started from it (the options selected in the requested roll's
  dialog) part of the run, replacing its staged state and appending their operations. Joining after the
  interaction answered, or without the acting actor, throws; `pending()` tells whether joins are still
  accepted, and `operations()` returns the run's operation log so far, so the sheet can commit the
  run's staged prefix once the roll was sent (see "Commit prefix" under Sheet UI surfaces).
  `RuntimeContext.party` tells whether each party member's player is connected. `selectTargets` offers
  only actors with a snapshot in `state.actors`; party members known by identity alone are not offered,
  because the browser has no host-linked data to act on other characters (task K).
- Bounds: each executed step—including template, branch and iteration bodies—charges the
  `MAX_EXPANDED_STEPS` budget; nested scopes are limited to `MAX_WORKFLOW_DEPTH`; `forEach` rejects
  collections longer than `maxIterations` (itself at most the runtime item cap) instead of
  truncating; rolls accept at most `MAX_DICE` dice of at most `MAX_SIDES` sides; expression-valued
  interaction bounds may not exceed `maxLimit`; staged state obeys task B's per-source and per-sheet
  limits.
- Diagnostics are `{path, code, message, source?, calls?}`. `path` is a JSON Pointer into the source
  automation, or into `/templates/<id>` for template steps, with `calls` listing the template chain.
  Codes include `reference`, `type`, `value`, `range`, `limit`, `unpayable`, `exhausted`,
  `interaction`, `handler`, `unsupported` and `source`.

`dispatch.ts` is the minimum sheet dispatch: `sheetSources` enumerates v2 sources in sheet order
after `syncAutomationState`, validating each block. Rows without an instance ID, invalid blocks and an
unreadable or newer saved state are reported as problems, never skipped silently; v1 sources are
ignored and stay on `engine.ts`. `sheetContext`, `v2Actions` and `runSheetRule` build a runtime
context from the sheet and run a rule without modifying it; Fear and other actors must be supplied by
the caller.

`passiveStatValues` (task O1) folds v2 passive operations into the browser's derived values. The v1
engine's `statTotal`/`statSources` iterate the same active sources as for v1 modifiers (equipped armor
and weapons, features including companion and effect features, heritage, loadout and borrowed cards,
inventory with quantity, and active effects) and add each v2 source's passive `modify` steps and
source-lifetime `grant` steps. `grant` of `hp`/`stress` folds into the HP/Stress slot capacity
(the v1 `hpSlots`/`stressSlots` tracked delta, reversed on removal), `grant` of `armor` into the
Armor Score, and stat grants like `modify`. This covers traits, Evasion, thresholds, Proficiency,
Armor Score, loadout capacity, breakdown rows, `actor.stats` in workflows and every v1 consumer of these
totals. `collectPassiveStats` evaluates synchronously and only the requested stat's steps (plus
`let`/`branch`/`forEach`/`call`), with `actor.stats` read lazily one value at a time, so a modifier may
read another derived stat as v1 `@total_*`/`traitValue` values do. Values must be whole numbers, as
every v1 modifier value is; fractions need explicit `floor`/`ceil`. A source whose value depends on its
own stat's total (directly or through other stats and sources), whose evaluation fails, whose value is
not a whole number, or which cannot run (no instance ID, invalid automation or saved state, or a
replacement weapon carried on an effect, which has no source instance) contributes nothing to that stat
and appears as a problem row in its breakdown. Cycle results do not depend on evaluation order.
`withDerivedValues` memoizes the fold for one read-only computation (each outermost derived-value call,
and the sheet view's page build); it ends with that computation, so changes are never served stale.
Passive `grant` of `hope` is not folded: v1 has no Hope-maximum modifier.

**Passive roll modifiers (task O2).** A *passive roll modifier* is a before-roll rule with `activation: "automatic"`
whose steps are all `rollModifier` and which has no `label`, `description`, `texts` or `presentation`
(`isPassiveRollModifier`); the v1 converter emits exactly this form for a roll-scoped `modifier`. The v1 engine's
`rollBonus` folds them beside v1 roll modifiers (`passiveRollModifierValues`, which shares O1's fold session and
`withDerivedValues` scope), so roll defaults, the dialog heading, "Applied:" line, preview, sent expression and breakdown,
including conditional and effect-gated rules, match the v1-only sheet: same source labels (a weapon is "Name - Feature"),
chat sources, order (active effects, then gear, features, heritage, cards, items) and whole-number rule. Trigger `on`,
`scope` and conditions are evaluated against the roll's `event.roll` and weapon (`sheetRollEvent`). A rule that cannot be
evaluated, or whose value is not a whole number, contributes nothing and is listed in `RollBonus.problems`, which the roll
dialog shows. Such rules are not listed as roll option rows. Rules with presentation, optional or required activation, or
other steps stay option rows. v1 matches a roll modifier's target against any roll tag while v2 triggers match the roll kind,
so the one divergence is the extra `action` tag that reaction buttons seed their first bonus with (v1 applies
`action`-scoped modifiers there, v2 does not). D1's sheet UI
surfaces are described below; G1's `buildBatch`/`commitBatch` helpers provide the host commit boundary.

### Machine markers and display texts (TX2a)

Code never matches on a text a player sees. Where it has to recognise a message, roll part or rule, it reads a marker or a
structured field, and the shown text is display only (so `texts.json` and entry texts can change it freely):

- **Chat report markers** (protocol, not texts): the first line of a report message, `ACTION USED`, `SHORT REST`, `LONG REST`,
  `DAMAGE TAKEN` (`ACTION_REPORT_MARKER`, `REST_REPORT_MARKERS`, `DAMAGE_REPORT_MARKER`; host `ChatReportMarkers`). The browser
  never shows that line; it renders its own banner. Changing a marker breaks older peers.
- **Death-move reports**: the host sets `deathMoveReport: true` on an action report message that records a death move (the
  browser shows the "Death move" banner). Messages of older hosts and stored history are still recognised by their title prefix
  `Death move - `.
- **Unpayable spends**: a runtime `unpayable` diagnostic carries `amount`; `blockedReason` reads it instead of parsing the
  message.
- **Report cost lines**: `applyReportLines` / `TextTemplates.applyReport` take a `leadingCost` flag from the caller (the first
  generated line is the run's cost line) instead of comparing line text.
- **Host-rebuilt lines**: the inviting character's capped Hope/gold gain of a claim (`AutomationBatch.InviterGain`) and Unyielding
  Armor's hidden roll (the option's line and the Armor line) are found and rebuilt from the data with `TextTemplates`
  (`trackGainLine`, `mitigationUsed`, `armorUsed`, worded as the browser's `operationLine` and `damageSummary`), not by an entry
  name or a pattern of the shown text.
- **Doubled damage**: the host marks the breakdown entry it creates for a doubled damage roll `doubling: true`; dice edits and
  Bone/Valor read the flag, and only rolls posted before it are recognised by the labels Smite, Invoke Torment and First Strike.
  Which incoming rolls double is still decided by those labels on the client's notes (v1 behaviour); an explicit flag would
  change which rolls double and is left for TX3b.
- **Dice resource note**: the breakdown note label `Dice resource` (`DICE_RESOURCE_NOTE`, host `WarriorAutomation`) is a
  protocol tag, not a text.
- **Manual override**: identified by its `source` (`manual:armor-slots`); its effect key `Manual override` is a stored machine key
  (`MANUAL_OVERRIDE_KEY`), its name is display text.
- `{source}` in a step's `unavailable` text is filled only through `formatText` (as every other template).

**Classification without display data.** A passive roll modifier (`isPassiveRollModifier`: automatic before-roll rule without
`presentation`, all steps `rollModifier`) and a roll reward bonus (`isRollRewardRule`, both validators: automatic after-roll rule
for the roller, no claims, section or `presentation`, all steps `rollReward`) are derived from the trigger, steps and
`presentation` only. `label`, `description` and `texts` never change the classification (before TX2a both required their
absence), so required texts can be added to these rules without changing what they do.

### Required texts (TX2b)

Every text a player sees of a rule is explicit data in the entry, so a search for it finds the file that holds it: no reader
has a default for a missing one (no `rule.label ?? source.name`, generated `<origin> - <source> - <label>` title or applied
label), and both validators reject a rule without one (code `texts`, path `/label` or `/texts/<field>`, message
`This rule requires texts.<field>: every player-visible text is set explicitly` or `This rule requires a label: ...`; checked
after the rule's other checks; `requiredRuleTexts` in validate.ts, `AutomationValidator.requiredRuleTexts`; blank counts as
missing). By what the app shows of the rule:

| Rule | Required |
|---|---|
| passive rule, roll reward bonus (`isRollRewardRule`) | nothing |
| passive roll modifier (`isPassiveRollModifier`) | `texts.applied` (its roll breakdown line; no label) |
| every other rule (it runs: run notices, commit label, `{label}`) | `label` |
| action, action timing | `button` unless chat-only or `presentation.hidden`; `chatButton` when the chat offers it (`visibility` `chat`/`both`, `offer: "allyDamage"`); `reportTitle` unless `noReport` |
| action, `downtime`/`rest` timing (a rest choice) | `button` |
| action or roll rule that requests, posts or reposts a roll (`requestRoll`, `requestChatRoll`, `requestDamage`, `repostRoll`, `dualityDice repeat`, nested steps included) | `roll` |
| before-roll rule | `name`, `option` (its row and run label); `applied` when it adds a `rollModifier` or `outgoingDamage`; `doubled` when its `outgoingDamage` has `multiplier: 2`, `combo` when it has `combo: true` (TX3b) |
| after-roll rule | `chatButton`; `reportTitle` unless `noReport` |
| claim | `chatButton`, `reportTitle` |
| `damage.before` (a mitigation option) | `name`, `option` |
| rest event (`rest.started`/`move`/`completed`/`ended`, a rest choice) | `button` |
| `rest.reported` | `reportTitle` |
| watch | `reportTitle` |

Other fields stay optional: `blocked` (a prefix of the blocker), `optionNote`, `report` (the generated lines are shared
phrasing, task TX2c). The entry-level `automation.texts.reportTitle` is no longer read: each reporting rule carries its own
(a converted v1 entry's entry-level title is copied into each reporting rule that sets none). An option row's value and dice are
appended after `texts.option` unless the text is the entry's own wording (any text other than the rule's label repeated, or
`{label}`), which may already name them.

**Filled with what players saw (TX3a).** `required-texts.ts` (`fillAutomationTexts`, host `RuleTexts`) writes a missing required
text with the default the app showed before, as literal text (braces doubled), named as the sheet shows the source:
`label` the source name (a `damage.after` rule: its ID, the only place it showed); `button`, `chatButton`, `roll`, `option` the
label (`button` of a highest-trait attack: `Attack {traitValue} ({trait})`, filled when shown); `name` the source name;
`reportTitle` and `applied` `<origin> - <source> - <label>` without repeats (`sourceActionLabel`; a claim's report title is its
label; a passive roll modifier's breakdown line the source name, a weapon's `<weapon> - <feature>`). The origin is the class name
for a class's features, the subclass name (without its class) for a subclass card's, the entry name for heritage and
transformation features; nested sources (an effect's own automation, its features, a companion option) have none. An effect with
`bindings` repeats its bound name and labels as `{source}` and `{label}`. The converter fills every conversion
(`loadCatalogSources`, `convertV1Catalog`, `convertV1Effect`, DM effects, stored copies and the one-time migration, which
converts a row as the catalog object it follows), and every generator of rules writes them: the help effect, a dice pool's die,
the Beastform effect, the state-field and resource-adjust rules, the host's DM effects (`DmCustomEffects.toV2`), Earth aura grant,
Unloaded effect, Forager options (`texts.chatButton`/`reportTitle`) and its rest runs. The host batch requires `label`.

### Required step texts, doubling and combo labels (TX3b)

**Rule texts.** Two more `texts` fields (`TEXT_FIELDS` in texts.ts, `TextTemplates.FIELDS`, the JSON Schema's `texts`), each
required on a before-roll rule by what it does (`requiredRuleTexts`, same code `texts` and message as above):

| Field | Required when | Shown as |
|---|---|---|
| `texts.doubled` | the rule's `outgoingDamage` has `multiplier: 2` | the doubling entry of the doubled damage roll's breakdown (e.g. `"Smite"`) |
| `texts.combo` | the rule's `outgoingDamage` has `combo: true` | the Combo Dice entry of the damage roll's breakdown (e.g. `"Combo Strike rolls"`) |

**Doubling is decided by the data.** `outgoingDamage {multiplier: 2}` is a rule's explicit doubling flag; in the maintained
catalogs only Smite (both rules), Invoke Torment and First Strike set it, as their card texts double the damage. Sigil of
Retribution adds d8s and has no multiplier, so it never doubles. The browser doubles the roll for the selected flagged options
(`damageRollFormula`) and marks every contribution of the request `doublingOption: {label, options}` (the first option's
`texts.doubled` and the applied labels of the doubling options, `RollContribution.doublingOption`; named apart from the posted entry's own `doubling: true`); the host resolves the doubled roll
from that marker and labels its doubling entry with `label` (`OnlineSessionServer.resolveDice`; an invalid marker is refused
"Invalid roll contribution"). The host no longer matches the labels Smite / Invoke Torment / First Strike on requests. The
posted doubling entry keeps `doubling: true`; rolls posted before TX2a are still recognized by those labels
(`PostedRollEdits.LEGACY_DOUBLING_LABELS`, stored chat history only).

**Combo and matching dice are found by markers.** A combo or matching-dice option always sends exactly one marked contribution of
its own: its first roll modifier whatever its value, or a zero one when it adds none. A combo's carries `combo: <texts.combo>`,
a matching-dice option's `matchingDice: true` (`RollContribution`). The host rolls the Combo Dice under the `combo` label (in place
of a plain zero contribution, beside one with its own value) and adds the matching-dice bonus to the marked contribution under its
own label (`OnlineSessionServer.anchorIndex`). A damage roll with `damageRules.comboDie` or `matchingDice` but no marked contribution is
refused ("Invalid Combo Die." / "Invalid roll contribution"); the host's old label searches ("Combo Strike", "Sacred Resonance")
and its fallback entry "Sacred Resonance" are gone. The posted Combo Dice entry is marked `comboDice: true`
(`PostedRollEdits.COMBO_ENTRY`, `RollDetail.comboDice`) and every roll the host posts with a breakdown carries`r
`markedEntries: true`, so posted-roll edits, `repostRoll` and the browser's dice pools read only the marker; only a roll without
`markedEntries` (posted before TX3b, stored chat history) is read by the label prefix "Combo Strike" (`LEGACY_COMBO_LABEL_PREFIX`).

**Step texts.** A step's player-visible texts are required too (`requiredStepTexts` in validate.ts,
`AutomationValidator.requiredStepTexts`; code `texts`, path `<step>/<field>`, message
`This step requires <field>: every player-visible text is set explicitly`; checked after the step's other checks; blank counts as
missing):

| Step | Required | Shown as |
|---|---|---|
| `requestAmount` without `inline` | `unavailable` | the blocker when no amount is available (shown as is) |
| `repostRoll` | `unavailable` | the blocker when no die is left to remove (`{source}` filled) |
| `requestChatRoll` with `minimumCount` | `unavailable` | the blocker when too few dice can be rolled (shown as is) |
| `summonEntities` | `unavailable` | the blocker when the Entity limit is reached (`{source}` filled) |
| `damageRules` with a dice rule (any field but `typeChoice` and `label`) | `label` | its damage pool's breakdown and weapon-rule label (`{source}` filled) |
| `bindPool` with `display` or `actor: "source"` | `label` | the bound pool's sheet field and its name in costs |

The readers have no fallback any more (`stepText` in required-texts.ts throws for a missing one): the shared phrases
`blocked.notEnoughAvailable`, `blocked.noDiceToRemove`, `blocked.notEnoughDice` and `blocked.entityLimit`, the source name of
a damage pool and the pool ID of a binding are only the converter's defaults. A transform or summon prompt is the calling
rule's required `label` (`promptLabel`, no fallback).

**Filled with what players saw (TX3b).** `fillAutomationTexts` also fills these (`defaultRuleText`, `defaultStepText`):
`doubled` the source's name (the name the host's label match normalized to), `combo` "Combo Strike rolls" (the host's former
label), each `unavailable` the shared phrase it showed (a `repostRoll`'s with the source's name as a literal), a `damageRules`
`label` the source's name, a `bindPool` `label` its pool ID. In the maintained catalogs that wrote 31 fields (20 `damageRules`
labels, 4 `requestAmount` reasons, 1 `summonEntities` reason, 4 `doubled`, 2 `combo`); the other step texts were already set.
The two `damage.after` rules labelled with their rule ID by TX2b (Blood-Touched and Valor-Touched, `damage-reward-1`) keep it:
the label shows only in the "<source>: <label> was not applied (...)" line of a rule that cannot be applied, which these valid
rules never produce.

### Entry texts out of code (TX3c)

Task TX3c moved the last entry-specific prose out of browser and host code. Visible wording is unchanged (goldens and snapshots
byte-identical); the converter writes the former code wording into the maintained entries (`PRE_TX3C_*` in required-texts.ts and
convert-v1.ts, generator defaults never read at runtime).

#### Death-move texts (TX3c)

A death-move declaration (`deathMove {kind, ...}`, not the `move` form) has a `texts` object (`DeathMoveTexts`, JSON Schema
`deathMoveTexts`); which fields it must set depends on its kind (`DEATH_MOVE_TEXTS` in schema.ts, `AutomationValidator.DEATH_MOVE_TEXTS`;
code `texts`, path `<step>/texts/<field>`, message `This step requires texts.<field>: every player-visible text is set explicitly`).
A `move` step with `texts` is rejected (`A death-move action (move) has no kind, moves, bonus, counter or texts`). Every field is a
template.

| Kind | Required texts | Shown as |
|---|---|---|
| `spectral` | `title`, `description`, `result`, `blocked`, `effectName`, `effectText`, `ended` | option title, dialog text, chat result, disabled reason, the Spectral Form effect, the "`{actor}`: ... ended" line |
| `egg` | `title`, `description`, `narrative`, `result` (`{narrative}`), `blocked` | as above; `narrative` is also added to the death narrative |
| `battleHardened` | `title`, `description`, `result` (`{amount}`) | |
| `unbreakable` | `title`, `description`, `result` (`{amount}`), `contribution`, `blocked` | `contribution` labels the d6 in the breakdown |
| `hopeSpend` (Blessed) | `field`, `wrongMove`, `notEnough` | the dialog's spend field; refusals |
| `mask` | `field`, `confirm`, `confirmMissing`, `blocked` | the token box, the wearing box and its refusal (browser and host), no tokens |
| `undying` (Won't Stay Dead) | `title`, `confirm`, `description` (`{before}`, `{after}`), `result` (`{amount}`), `resultLast`, `applied` (`{recovery}`), `unavailable` | recovery button, dialog and chat badge; the conversion's consequence lines and refusal |
| `lifeWard` | `consumed`, `consumedNone` (`{actor}`, `{caster}`, `{amount}`), `restEnded` (`{actor}`) | the ward's report lines |
| `hopeBonus` | none | |

The host sends what the browser shows (additive fields): the options response's source options carry `description`, bonuses
`field` (and the Mask's `confirm`, `confirmMissing`); a Risk It All roll's `deathResult.undyingTexts {title, confirm, description}`
when the character has an alternative recovery. A roll posted before TX3c has none and keeps its old wording (stored chat history
only, `undyingTexts` in death.ts). A Life Ward given before TX3c is worded by its card's catalog declaration. The Life Ward /
Spectral Form report keeps one title, `death.reportTitle` with the shared `death.stateLabel`; a bonus request without its source is
refused with the shared `death.refuse.bonusUnavailable`.

#### Companion texts (TX3c)

A `companion` declaration requires `texts {weaponFeature, weaponText, command}` (`COMPANION_TEXTS`, same code and message): the
feature of the companion's attack row and the command text a companion roll's source shows. The row's name is the shared
`companion.weaponName` (`{companion}: {attack}`). The Armored refusal and intercept line name the declaration's armored option.
A `companionIntercept` step requires `confirm` (same code and message): what the damage dialog asks before the companion takes
the hit. The companion's generic lines (marked Stress, unavailable, returns, the last-HP rescue, the downtime clear, the Armored
lines) are shared `companion.*` keys.

#### Party grants (TX3c)

`Effect.partyGrant {effect, dismiss}`: while the holder carries the effect, the host gives every party character (the holder
included) one copy of `effect` per holder (`PartyGrants.java`), which its owner cannot remove; the effects list shows `dismiss` as
the reason. A missing copy is given again; copies end with the granting effect. Copies are host instance data:
`partyGrantFrom` (`<holder id>:<grant key>`), `partyGrantDismiss`, `sourceActorId`, and `source` (the granting effect's source).
The granted effect cannot grant another, has no bindings and no expression (`A granted effect cannot grant another`, `The host
gives a granted effect without evaluating bindings` / `... an expression`, code `context`). The Elemental Aura: Earth effect
declares the former host-built Earth bonus this way; the host no longer finds "Elemental Aura: Earth" or "Channeling: Earth" by
name. An aura applied before TX3c takes its `partyGrant` from its catalog definition on hydration (`PartyGrants.migrateStored`,
only with a compendium folder whose copy the aura's `source` finds). A copy built before TX3c (`earthAuraGrant`) is replaced on
the first synchronization at which its druid's aura carries `partyGrant`; until then it is kept as it is (still unremovable,
logged once), so a missing catalog never takes a grant away.

#### Shared phrasing (TX3c)

Generic wording that is the same for every entry is in `texts.json`: the Unloaded effect and Reloading check
(`effect.unloaded.*`, `blocked.unloaded`, `roll.reloading.*`, `{weapon}`), Forager's lines (`rest.forage.*`, named by the foraging
card as `{source}`), the doubling and damage-rule note impacts (`damage.note.*`), the combo dice limit
(`roll.blocked.comboDiceLimit`), the weapon-rule note impacts and their generic label (`damage.note.onesAs`, `.explodeOnce`,
`.explodeRepeat`, `.onesBonus`, `.weaponFeature`), the maximized-die note (labelled by the option's `texts.name`), the host's
sheet-save refusals (`sheet.blocked.*`, the locked-HP one named by its effect) and the forage refusals (`rest.blocked.forage*`;
a foraged consumable is counted by its flag or catalog id, no longer by a "Foraged " name prefix). The maximum-ones and reroll-below notes are labelled by the sources the browser names in the
request (`damageRules.maximumOnesLabel`: the damage rules label; `damageRules.rerollBelowLabel`: the option's shown name);
without a label the host adds no note.

### Sheet UI surfaces

Task D1's shared sheet surfaces are data-driven: they do not branch on feature, card or rule names.
`surfaces.ts` builds source/action/resource/counter read models and before/after roll views;
`widgets.ts` renders the rows, option controls, reports, inline status and themed choice/amount dialogs.
`view.ts` delegates v2 sources to `v2SourceRow`, adds v2 options to the roll dialog and displays v2
resources in the header (adjustable by hand once a commit callback exists, see below). `ResourceView.group` is respected and `cardOnly` resources are
omitted from the header. The header follows v1's placement (`headerResources`): resources of active class, subclass, heritage,
equipment and effect sources show there; those of a domain card (loadout or borrowed card, or a spell) or an inventory item or
consumable, any resource sharing such a source's pool, and a binding of another character's pool (`bindPool {actor: "source"}`,
v1's witch-linked resources) show only on their own card or effect row. Read-only sheets disable v2 controls.

**Interactions and display hints.** `choose`, `selectTargets`, `selectEntities`, ordinary `requestAmount`
and `requestRoll` use themed dialogs; cancellation cancels the workflow. A before-roll rule can start
with inline `requestAmount` and `choose` controls. A bounded amount supports a literal `default`,
optional `initialFrom: "attackFear"`, `unavailable`, `costSuffix`, `bonusSuffix` and, for the ordinary dialog, `submit` (the label of its confirming button, default "Continue"); the attack Fear
face is used only when it is a whole number in range. An inline choice has unconditional explicit
options, exactly one selection, an optional literal/expression default, optional numeric option details
and an optional accessible label. Controls appear beside the checkbox and bind before preview/staging,
without another dialog. Other inline placements are rejected. Honors include
`presentation.hidden` (including hidden automatic rules), `presentation.confirm`, `presentation.noReport` (true on an action or, task G2c, an after-roll rule: no "ACTION USED" report is logged when it completes, as v1 does for a resource-roll dialog and for the chat rolls and damage its host or chat card made for a trigger), `presentation.explicitReport` (true on an action, task F2: its report lists the leading cost line and its own `report` step lines only, not the lines generated for its other state changes),
`presentation.cardOnly`, `presentation.hideProseControls`, `presentation.resourceLayout: "card"` (resources stay in the
header and on the compact source card but leave the action row), `presentation.effectCounters` (read-only
"value / dMax" or "Inactive" of the first active effect with that name, from its number state `counter` and the state
step's derived, never-saved `max`), `presentation.dicePools` (task Z3, [Z3: dice pools](#z3-dice-pools): the held die effects of a
key with their saved face and their own action rules as controls, in the header and on the quick-access card), trigger visibility/timing/section/default
activation, and the documented `texts` fields. Before-roll `presentation.selectionGroup` blocks
mutually exclusive selections across v1/v2 rows. Before-roll `presentation.optionValue` optionally
specifies the numeric row preview independently of the mechanically evaluated modifier (v1 alternative
bonus sources do not change the ordinary per-unit row text); `presentation.optionDice` similarly
preserves the unselected dice preview. `mergeRollModifier` keeps converted v1 modifier terms in their
original aggregate expression, while native rules retain their separate terms. `optionId` and
`optionOwnUses` retain selected source/option tags, including independent-use keys. Action amount selection precedes
`presentation.confirm`; cancelling either stage does not pay, report or commit. Availability is checked
before enabling controls and again at runtime. `keepItem` has no UI surface: v1 conversion preserves
it by omitting the `consumeItem` step. With a commit callback, v2 resources are set by hand like v1 resource
inputs (task F1): `resourceAdjustment` stages one `change {operation: set}` run, clamped like v1's
`resourceGroupRoom` to 0, the resource maximum and, when the resource itself declares a `groupMax`, that limit minus
every other member of its group, computed by the runtime's own capacity rule (`resourceCapacity`, task N2: a shared
pool's group is the character's pools and v1 resources of that group, each key once; a local resource's is its own
source's local resources; the input's `max` shows that room, `ResourceView.room`), and commits it with no report; without a callback, and on
read-only sheets, the inputs stay read-only. Rest/downtime
actions are not implemented in the sheet. `adjustDamage` and `damageGate` are read by the incoming-damage dialog only
([Incoming damage and mitigation (L1)](#incoming-damage-and-mitigation-l1)). Entity display and entity-change reports are task
J0's (see [Entities (J0)](#entities-j0)).

**Modes (task F2).** The source row shows each mode group with an active mode as a read-only field: the group ID as its
label (`elemental_form` reads "Elemental form") and the name of the effect the group's `setMode` step applies for that
mode (else the mode ID); a group without an active mode shows nothing (`SourceView.modes`, `modeField`). An action
report names a mode change instead of the effect it applied or removed for it: `entered <mode effect name>` for a
`setMode`, `left <mode effect name>` for the previous mode's effect that `setMode` or `clearMode` ended (named by the
source's `setMode` definitions when an earlier run applied it). Item use (`consumeItem`) adds no report line, as v1
logs none when an action uses up a consumable.

**Commit boundary and folded operations.** `SheetViewOptions.onV2Commit` receives the actual
`V2CommitRequest { actor, sources, label, runs[] }`. Each run carries `source`, `rule`, `label`,
optional `event`/`phase`, `before`, completed `result`, `folded` operations, and a report. A selected
roll-option stage runs rules in order on chained state and sends all runs in one callback; each run's
state-changing operations remain in `result`, while classified roll-pipeline operations are in
`folded`. Before-roll modifier expressions read the panel's original pre-payment snapshot via
`RuntimeContext.rollSnapshot`; costs and other ordered steps continue to read chained staged state.
The default callback only shows a notice, returns `false` and applies nothing. On Online Play the sheet uses
`hostCommit` (task F1): every request becomes one atomic G1 batch, so several runs commit all or nothing. A
request's optional `reports` are its chat records (the "ACTION USED" cards the sheet would log); an adapter
that posts them with the commit sets `commitReports`, and the sheet then logs a report only for a run applied
without the callback. Roll-option stages, table options and resource adjustments carry no report, as in v1.
`SheetViewOptions.v2Party` supplies the party to `sheetContext` (`party`) for `selectTargets`.

Before a roll, `rollModifier` contributions and `rollDifficulty` plus supported `dualityDice` changes
are folded into the outgoing roll (difficulty and Duality changes apply to action/reaction rolls).
Passive `damageRules` feed the outgoing damage request. `rollOutcome` before a roll, `damageRules`
from a selected option, and `adjustDamage`/`damageGate` (validation keeps both in `damage.before` rules) are blocked; unsupported roll operations are not silently
applied. Staging is local (the selected options run on the sheet's state, asking only the player), and nothing
host-bound comes before the dice (task F1b): the roll is sent first, as v1 sends it, with the staged roll changes
folded in, and the stage commits afterwards (`V2CommitRequest.rollSent`). A send that fails commits nothing, and the
dialog stays open to retry (the retry stages again, replaying the same dice). Inside a requested roll (and in the damage
dialog of a `requestDamage` step) the options are previewed and staged from the requesting run's staged
state and join it through `NestedRuns` instead of committing separately; joining is local, so it happens right after the
send, before the dialog closes. Options that roll a table commit the steps before the table with the stage, and the
table onward runs after the send (see `spend` above). The automatic after-roll triggers of a roll the sheet sent wait
until the commits sent with it (its options' stage, the requesting run) have settled, so their batch starts from the
committed sheet and neither batch is stale; that wait happens after the roll is already in chat.

**Commit prefix (requested rolls, tasks F1/F1b).** A run cannot finish before its requested Duality roll is posted,
since it continues with the result. The roll owner sends the roll at once and, once the dialog's options joined, calls
`RollGate.posted` on the `NestedRuns` handle: the sheet then commits the run's staged prefix (its operations so far, the
joined options included, folded roll operations left out) as one batch with no report, from the run's starting state,
in the background while the run goes on with the roll's result. When the run completes, the rest of its operations
commit as a second batch after the prefix and from the prefix's staged state, with the run's whole report (logged
locally when nothing is left to commit). A prefix the host rejects leaves the roll in chat; the player is told "The roll
was sent, but its automation costs could not be applied: <reason>", the sheet reloads the committed state, nothing is
retried automatically, and the rest of that run is not committed on its own. A lost answer keeps the request-ID flow: the
player may resend the same batch, never blocking the roll. A cancel, a failing later step or a rejected second batch
leaves what v1 leaves: the posted roll and its paid prefix. A run with several requested rolls commits one prefix per
roll, in order. A send that fails (not connected) commits nothing and cancels the run. A `requestDamage` run continues
once the damage roll was sent and the dialog's options joined, and commits as one batch after the send, since the run
never learns the damage result. A `requestChatRoll` is sent when its run completes, right before the run's commit, so a
run cancelled or failing before then posts no roll and pays nothing; a post that fails commits nothing. `requestRoll` runs
only in action rules (validation code `context`, checked again by the runtime for steps a template reaches): roll options
and after-roll triggers commit with or after another roll, and v1 never requested a roll from them. The automatic
after-roll triggers of these rolls wait until the requesting run has committed (or ended).

Accepted difference from v1: a cost batch the host rejects (stale or invalid) after its roll was sent leaves an unpaid
roll in chat, as v1 can when its own cost update fails after the send; the player is told, and the sheet shows the
committed state. The roll owner shows a batch's committed roll operations (`automationRolls`) on its action report as a
collapsible "Rolls" breakdown with each roll's dice and total.

After a roll, `rollModifier`, `rollOutcome`, the `dualityDice` `swap`, `bonus` and `reroll` operations and
`editDice` of the event roll stay in the commit run's `result` with the run's `roll`, for the host to apply
([Posted-roll changes](#posted-roll-changes-g2a)); a `dualityDice` `repeat` is folded and posted by the roll owner
before the run commits (task F1b: nothing host-bound comes before a visible roll), and the run, with its per-roll claims,
commits right after it. A clicked trigger takes its claims on this sheet at once, so a second click or another rule of its
claim group posts nothing; the claims are released when nothing was posted or applied. A repeat that could not be sent
commits nothing, and a commit or claim the host rejects after the repeat was posted leaves the repeat in chat with "The roll
was sent, but its automation costs could not be applied: <reason>". The repeat's own automatic triggers wait for that commit. `rollDifficulty`, `damageRules` and `adjustDamage` after a roll stay blocked. `editDice` of a
roll made by the rule itself remains an ordinary operation. A declined or failed after-roll run is not reported as applied.

**Requested rolls.** With a live `SheetBus`, a request opens the roll dialog for the requested trait,
attack/reaction mode and difficulty, with `texts.roll` as its title when present. The requested reaction
mode is locked, and the rule's roll source is attached to the outgoing request. Runtime requests carry
`origin {source, rule, action?}`; converted `requestRoll.action` retains the v1 action ID. The sheet
resolves that source instance to its canonical feature/card tag, including nested spells, and adds
`featureAction:<card key>:<action>` for card actions. These mechanical identities survive posted-roll
reconstruction and `source:<exact tag>` trigger matching. Highest-trait buttons retain
`Attack +N (Trait)`; missing trait/Spellcast/Beastform availability disables the button with the same
blocker as v1 and is still defended at execution. Requested rolls do not invent a generic "rolled N"
report line. `automation.presentation.spellcastDifficulty` supplies prose Spellcast difficulty before
sending, including nested spells; it is not a posted-roll edit. The workflow accepts
only the matching ref from this sheet; it cancels on dialog cancellation or disconnect and times out
after 30 seconds if no matching roll arrives (including a host-rejected roll). A failed/declined roll
does not commit the outer run. Snapshot replay does not deliver roll messages to `SheetBus`, so it
cannot satisfy a pending requested roll; replay behavior is unchanged.

**After-roll controls and execution.** Every sheet a client controls paints its controls on a roll's chat card: optional
`self` and `any` rules on the sheet's own roll, `ally` and `any` rules on another character's roll
([Per-roll claims and audiences](#per-roll-claims-and-audiences-g2b)), in their configured/default section; hidden optional
rules stay hidden. Automatic rules have no button, including hidden automatic rules: they run once per sent roll of the sheet,
sequentially on staged state, with one commit request for all eligible state changes. Duplicate delivery is ignored. A rule
whose per-roll claims the roll already holds is not shown. A repaint reuses the same control and status element for a given
roll/source/rule; a running claim cannot run twice.

**Roll events and reconstruction.** `sheetRollEvent` supplies the before-roll fields from the actual
dialog input: tag-derived kind, tags, selected weapon/name/effective range/ownership, magic, damage
source and active spell card/domain. After-roll fields are reconstructed from the host message. When its
`ref` matches a roll sent by this sheet, saved request details preserve the selected weapon (including
feature or inactive weapons), tags and roll source; otherwise message-based reconstruction remains the
fallback (weapon lookup is limited to active and companion weapons). Each dice term of a `RollDetail`
expression claims its own faces in order, with that term's sides and keep/drop rule (as the chat card
shows them); faces no term accounts for are omitted, and a plain roll without a breakdown is read as one entry of its
expression. `RollDetail` does not transmit kept/dropped status; the browser and the host both derive it from the
expression and the current faces, including after host-applied edits ([Posted-roll changes](#posted-roll-changes-g2a)). Malformed rolls safely produce
no triggers. The schema fields and their producer tests are in `roll-event.ts` and `roll-event.test.ts`.

**Remaining gaps and backlog owners.** F1 delivered the atomic D1/G1 multi-run commit integration (including
requested-roll batch safety), manual resource adjustment, chat display of G1 `automationRolls`, and party
inputs for `selectTargets`. Party members known by identity only are not offered yet: acting on them needs
host-linked actor data, which K owns. F2 delivered mode display and item-use/mode-change reports (see Modes above);
J0 delivered entity display and entity-change reports ([Entities (J0)](#entities-j0)). G2a added host-applied posted-roll
changes and decided the `RollDetail` kept/dropped semantics; G2b added host per-roll claims, the scope check and ally/any
audiences; G2 must assess `RemoteCompatibility.VERSION` for any further protocol change. L owns rest/downtime actions and `adjustDamage`.
Task M1 delivered the public expression-evaluation API ([Public expression evaluation (M1)](#public-expression-evaluation-m1)) that replaced the D1 trial-run probe. D2/G2 retain their
converter inventory scopes. The schema permits `activation: required` only on before-roll triggers, so
after-roll required activation is not a gap.

### Public expression evaluation (M1)

Two functions evaluate a v2 value (a literal, an `{expr}` or a record of them) without running a rule:

- `evaluateToJson(value, env)` in `evaluate.ts` evaluates it in an `EvalEnv` and returns JSON (handles as tagged identities). It
  throws `EvaluationError`.
- `evaluateExpression(ctx, source, value, {trigger?, event?, lets?})` in `runtime.ts` builds the environment of `source` on the
  sheet `ctx` describes (the scope a step of that source sees, including `results` bound by earlier `let` steps passed as `lets`
  and `event` of the given `trigger`; default an `action` trigger without event) and returns `{ok: true, value}` or
  `{ok: false, diagnostic}`. It is synchronous and read-only: nothing is staged, committed or asked.

D1's `probe` in `surfaces.ts` (costs, previews, resource views, trait and amount bounds) is a thin wrapper that returns the value or
`undefined`; it no longer runs a one-step rule on a staged copy. One difference follows: a row with no quantity left (an inventory
item at 0) no longer makes a probe fail with "None left"; the run itself still refuses.

### v1 conversion subset and parity fixtures

Conversion is conservative, deterministic and non-mutating. It changes the envelope version and the
explicit automation sources only; it never wraps an opaque v1 object in a nominal v2 rule/handler.
Fixtures in `src\test\resources\daggerheart\automation-v2` pair reviewed v1/v2 documents for class
features, conditional passives/options/reactions, resource costs, limits, effects/consumables and
nested grimoire spells. A native v2 workflow fixture exercises template and typed-handler reuse with
different names/parameters. TypeScript tests also exercise all nine categories and malformed input.

Supported automation fields are `resources` (`id`, `label`, `initial`, optional `max`, plus supported
`resetOn`, `longRestLoss`, `group`, `groupMax` and `cardOnly`), `uses`, `damage` and
`damageTypeChoice`, `modifiers`, `actions`, `rollOptions`, `rollTriggers`, their corresponding
`conditional*` arrays, `manual`, and `texts`. Ordinary action resource steps and simple modifier
effects, literal single-pool dice, explicit costs and common feature/effect/resource/loadout gates
convert. D2 additionally converts action `table`, `selectAmount`, `confirm`, `costConditions` and
`actionRoll`, `Automation.hideSpellcast`/`spellcastDifficulty`/`experienceRefund`, and roll-option
`diceByFeature`, `diceConditions`, `quantity`, `exclusive`, `resourceMultiplier`, `dieSizes`,
`input`, `experience`, `traitChoices`, `chooseTrait`, and the blocker forms of `selectAmount`, `resourceRoll`,
`actionRoll`, `sendRoll` and `timing`. Details:

- `@level`, `@tier`, base/derived trait/Spellcast/Proficiency values, Hope, GM Fear, Armor values,
  domain-card counts and unambiguous declared custom resources become explicit typed expressions.
  Base `@proficiency`/`@spellcast`/`@Trait` must not become their derived `@total_*` counterparts.
  Report-specific current-trait semantics, rounding/clamps and the nonempty-Armor condition are retained.
- Resources remain uncapped when no maximum exists; v1 initialization clamps explicitly when a cap
  exists. No recharge is invented. Declared resources share the character pool of their ID and other referenced IDs
  are bound to it (task N2, see [Shared and cross-source pools](#shared-and-cross-source-pools)); duplicate global pool
  declarations inside the input catalog and case-ambiguous pools fail.
  Cross-catalog bindings are not resolved by this single-document converter; callers must establish
  self-contained sources before adopting converted catalogs.
- `uses` becomes a declared `source` counter. An action/option/trigger's own `uses` overrides that
  source limit with an independent counter, as in the current interpreter; `usesSource: false`
  bypasses only the source counter. IDs use `action-`, `option-`, `trigger-` prefixes; passive IDs use
  their original array/index. Saved legacy counters are mirrored to these IDs (see
  [Persisted automation state](#persisted-automation-state)).
- Roll option contributions precede payment. Level dice select the highest matching threshold, with
  an explicit fallback; only options support current v1 `@tier`/`@fear` dice counts. Weapon-owned
  scopes, required/default selections and after-roll audiences remain explicit.
  Quantity scales ordinary `value`, dice counts and costs, but not alternative bonus sources.
  Mixed fields retain v1 precedence: resource multiplier, trait value, derived Proficiency, ordinary
  value. Custom labels and per-unit previews do not acquire a second rendered bonus.
- Inline die sizes replace the final dice after quantity and conditional variants; the first size is
  the row fallback when no die is specified. Numeric input uses its own label, bounds and default in
  preference to quantity's control. A valid preceding attack Fear face can initialize it without
  modifying the posted attack. Passive stat modifiers of v1 and v2 sources, in the same source or another,
  are part of the sheet totals these options read, so none of these fields is restricted by them.
- `traitChoices` becomes an inline `choose` step (prompt and aria label "Damage bonus trait", one option per
  allowed trait labelled with its total, `Finesse (+2)`) whose default is the trait with the highest total, the first
  listed winning a tie, and the option's value is the chosen trait's total (precedence as `traitValue`). It rejects an
  empty or repeated list, an unknown trait, and a `resourceMultiplier`, `effectValue` or `chooseTrait` beside it.
  `chooseTrait` becomes the same select over all six traits ("Weapon trait") followed by a `rollTrait` step, on a weapon
  attack only (`event.roll.weapon` and the `attack` tag); the option itself adds 0.
- Gates v1 only checks in `actionBlocker` show a disabled row, so they become leading `require` steps in `actionBlocker`
  order (before uses and costs), while gates v1 filters on stay rule conditions that hide the row. Disabled: on sheet
  actions `loadoutDomain` ("Requires more matching domain cards in the active loadout"), `requiresZeroHope` ("Requires zero
  Hope"), `minimumHope` ("Not enough Hope"), `excludesFeature` ("This option has been replaced by another feature"),
  `requiresEffect` ("Required effect is not active"), `excludesEffect` ("Effect is already active"), `requiresResource`
  ("Requires <label>") and `resourceEmpty` ("Only while <label> is empty"); on roll options only `minimumHope` and
  `requiresZeroHope`; on roll triggers `minimumHope`, `requiresZeroHope`, `requiresFeature`, `excludesFeature` and
  `excludesEffect`. Hidden: everything else, and `requiresFeature` on a sheet action or roll option. A sheet action's `requiresFeature` condition reads `hasSheetFeature`, because v1 hides the button unless the sheet's own feature list names the feature; options and triggers read `hasFeature`. An action's own
  `selectAmount` shortfall is still reported by its dry run after these checks.
- `selectAmount`, `resourceRoll`, `actionRoll`, `sendRoll` and `timing` on a roll option, and `timing` on a roll trigger,
  do nothing in v1 beyond `actionBlocker`, which shows the row disabled with a message: `Not enough <resource>` while the
  `selectAmount` resource (else the `resourceRoll` resource) is below the `selectAmount` minimum (default 1; a
  minimum of 0 or less never blocks), `No Spellcast trait is available` for a Spellcast `actionRoll` while the sheet has
  no Spellcast trait (a trait worth 0 counts, so the check reads `actor.hasSpellcast`), `Requires a positive Spellcast
  trait to roll dice` for a `sendRoll` whose dice use `@spellcast` while the base Spellcast value is below 1, and
  `Choose this move in the rest dialog` for `downtime` or `rest` timing. Each becomes a leading `require` step, emitted in
  that order. The host reads `sendRoll` and `resourceRoll` from sheet actions and roll triggers only, so a roll option's
  forms never run. The trigger forms of `resourceRoll` and `sendRoll` still reject (G2); the other trigger forms convert (G2b,
  below).
- An Experience option replaces Hope with Stress and applies its configured multiplier. The first
  eligible feature or heritage refund rolls on Experience use and reports whether that resource was
  refunded. Selection, combined affordability and replacement conflicts are checked before sending.
  The Experience payment remains after successful send; D1/G1 v2 option commits are before send and a
  failed-send retry reuses the committed stage rather than paying it twice.
- `when: "failure"` stays table-confirmed, not a newly invented known-failure test.
  `successIfKnown`, `failedOnly`, critical/ordinary Hope distinctions and explicit known-success
  requirements remain separate conditions. Outcome conversion never grants Hope automatically.
- Weapon and casting identity gates read the producer-supplied `event.roll` fields. `weaponRange` on
  options and triggers matches any selected weapon (companions included) case-insensitively. Trigger
  `weaponRanges` requires `ownWeapon`, while option `weaponRanges` accepts any selected weapon but not
  `spelldamage` rolls. Option `weaponName` requires `ownWeapon` and an exact name, trigger `weapon` requires an
  exact name, `damageSource` requires a damage roll from that exact source, and `spellDomain`
  compares the casting card's domain. `magicAction` matches the `spellcast` tag, or the `attack` tag
  with `event.roll.magic`; magic damage alone does not match. These fields are rejected on plain
  actions, where v1 ignores them, and an empty `weaponRanges` list is rejected because it never
  matches.
- Sheet conditions (`markedHp`, `feature`, `stressFull`, and `unmarkedHp` with both `min` and `max`)
  become explicit actor/feature tests. A single `unmarkedHp` bound never matched in v1 and is
  rejected. Effect-owned `resources` convert to the effect automation's own pool declarations, and the effect lifetime and
  end fields to `ends` and `while` (task G3a, see [Effect lifecycle](#effect-lifecycle-g3a)).
- Action dice amounts become named `roll` outputs used by subsequent changes. Reports reading a
  custom resource snapshot it before costs; other report amounts are bound after costs but before
  steps. Effect keys retain v1's actor-wide replace-by-name semantics using `replaceKey`.
  Consumable actions consume one unit unless `keepItem`; options consume only when explicitly
  configured, never just because the source is a consumable.
- `proficiency`, `damageDie`, `multiplier` and `magicDamage` on a roll option become one `outgoingDamage` step (see the primitive table);
  `magicOnly` on an option or trigger becomes the gate `event.roll.magic`. An option converts only on a damage roll, because v1 reads the
  selected weapon's own damage type there and `event.roll.magic` does not cover a companion weapon on an attack; plain actions reject it as inert.
  `maximizeDie` becomes the `maximizeDie` setting of that step; it is offered with a weapon on damage rolls only. `secondaryWeaponDie`
  becomes a one-die `rollModifier` whose sides are `weaponDie("secondary")`, gated on that being positive; v1 lets it replace every other
  dice field, so those reject beside it.
- `sendRoll` on an action becomes a `requestChatRoll` step placed before the action's spends and uses. The dice are
  `<count>[d<sides>[kh<keep>]]` where the count is a whole number or an @value v1 substituted (`@tier`, `@spellcast` with the base
  Spellcast clamped at 0 and a positive-Spellcast blocker, `@total_proficiency` at least 1, `@armor_available`, `@armor_score`, or a trait
  total before a die), `base: "evasion"` adds the Evasion, and the request is sent with the source's roll source and row label. A
  `sendRoll` beside `actionRoll` or `damage` rejects (v1 never sends it), and the trigger and option forms reject because v1 runs them on the host.
- `resourceRoll` and `hopeDice` on an action become `requestAmount` (prompt "Hope to spend" or "Stress to mark", button "Spend Hope and roll" / "Mark Stress and roll",
  blocker "Not enough Hope" / "Not enough free Stress", task TX0b), a `requestChatRoll` of that many dice (`spent`, `spentOne` "handful of gold" for a gold roll, plus `damage` for a typed roll and `bonus` for `bonusPerDie`) and a spend of the chosen
  amount appended to the action's ordinary spends. The rule carries `presentation.noReport`, because v1's dialog logs no report. Only domain cards and inventory
  items convert (v1 reports "This card is no longer in your active loadout." for any other source), gold rolls spend handfuls of 10 coins from the gold
  core track (task N2), and a declared cost of the rolled resource, `selectAmount`, `confirm`, `actionRoll`, `damage` and `sendRoll` beside it reject (v1 replaces or
  ignores them; v1 also asks to confirm before the amount, v2 after it). If the roll cannot be sent, v1 keeps its amount dialog open with "Not connected. Nothing was spent." for a retry (and a new amount); v2's amount dialog has already closed, so the roll owner offers a "Try again" prompt that re-posts the same roll, and a cancel pays nothing and logs nothing. Hope dice leave v1's button enabled at zero Hope with a dialog that cannot be submitted; v2
  disables the button with "Not enough Hope".
- `allResourceDice` becomes a `require` (the pool is not empty; message "<source>: no dice left") followed by a roll modifier of the whole pool. It replaces every other
  dice field, so those reject beside it, and so does `required` (v1 keeps a required row ticked and blocks the whole roll while the pool is empty; v2 leaves a blocked row out). v1 lets the empty-pool row be ticked and blocks the send; v2 shows the row disabled with the same message.
- `linkedDamageTrait` (with `linkedDamageMultiplier`, default 2, a whole number from 1 to 100, scaled by a `quantity` like v1) and `combo` become the `linkedDamage` and
  `combo` settings of the option's `outgoingDamage` step. A multiplier without a trait rejects (v1 ignores it).
- Roll trigger posted-roll fields (G2a). `swapDuality` becomes an after-roll `dualityDice swap`, offered only on a Duality roll with
  different Hope and Fear dice (v1's chat card hides it otherwise). `rerollDualityDie` becomes `dualityDice reroll` of that die and
  `dualityDieBonus {die, value}` (a whole value from 1 to 100) `dualityDice bonus`; v1's host rejects either on a roll without
  Duality dice after the click, v2 shows the button disabled with the same message through a leading `require`. `reroll` becomes
  `dualityDice repeat` with `die` `duality` or `hope` (`advantage` and `disadvantage` become `withAdvantage` and `withDisadvantage`),
  placed after the spends and uses because v1 pays on the host before the roller's client sends the reroll; `reroll: "fear"`
  (v1 repeats the whole roll), `advantage`/`disadvantage` without a `duality` reroll or with each other, and `hostRollAction`
  (G2c) reject. `containsDie` becomes the condition `contains(event.roll.faces, N)` and `weaponDamage` the condition
  `event.roll.kind == "damage" && event.roll.weapon && !contains(event.roll.tags, "spelldamage")`; v1 reads the message's weapon
  name, v2 the reconstructed weapon, so a weapon unequipped before the click no longer matches. `rerollAnyDie` and
  `damageDiceBelow` only parameterize `damageDice` and convert with it (I4), and `halfProficiencyDamage` needs the weapon form
  of `requestDamage` from an after-roll rule (G2c); all three still reject.
- Roll trigger claims, amounts and choices (G2b). `exclusiveRollGroup` becomes the trigger's claim `group`, `repeatable` its
  `repeatable`, and a `dualityDieBonus` beside `endEffect` an actor-wide `group` named after the effect (v1's once-per-effect
  claim; beside an `exclusiveRollGroup` too it rejects). `endEffect` becomes a `removeEffect` of the effect name (a v1 effect's key)
  after the posted-roll changes and before the steps; `removeEffect` keeps protected (DM-managed) effects, as v1 does. Before the
  spends, and in this order, a trigger asks for `selectAmount` (`requestAmount` of its label from `min`, default 1, to what is
  available, with v1's "Not enough <resource>" leading `require`), `tokenGain` ("HP marked by the target", 1 to `max`),
  `spendHopeAmount` ("Hope to spend", 1 to the current Hope, "Spend Hope") and `choices` (a `choose` titled with the label). After
  the spends and uses: the selected amount is added to the cost of its resource and reported "Selected N <resource>."; the tokens
  pool is set to `min(max, pool + amount)`, lowering a pool above `max` as v1 does ("Gained N <pool label> (total/max).", v1 always writes "Feed tokens"); the Hope is spent ("Spent N Hope."). `store` clears and refills
  that pool with the amount plus `base` before the steps, `addToRoll` adds the amount to the roll in chat (rejecting `addDice`
  beside it), and `heal` rejects. Each choice is a `branch` on `contains(results.choice, id)` whose `addDice` and `steps` replace
  the trigger's. `costConditions` on a trigger only disables it in v1 (its host pays the declared cost), so each conditioned
  resource becomes a `require` of the conditioned amount with costBlocker's message before the spends. `table`, `confirm` and
  `keepItem` are inert on v1 chat triggers and convert to nothing; `actionRoll` converts like the roll-option form (a Spellcast
  `require`). Minor differences: v1 opens the Hope dialog at zero Hope (v2 disables the button with "Not enough Hope") and shows
  a fixed note there, and v1 renames a chosen benefit's report "label: benefit".
- `hopeDice` on a roll option or trigger is a documented no-op (only the sheet action button reads it); `resourceRoll` on a roll option disables the row while the resource is empty (see above), and on a trigger rejects (the host runs it).
- `damage` on a sheet action becomes a `requestDamage` step placed before the action's spends and uses (v1 opens the damage dialog first and charges the
  action once the roll was sent, so a cancelled dialog pays nothing). Literal dice convert, and so does a source resource before the die (`@name`, read when the dialog opens, at least 0). `type` becomes `damageType`,
  `count: "spellcast"` becomes `spellcastCount`, `extraDice: 0` is dropped. Beside `selectAmount` the dialog previews and charges the chosen amount like v1. It rejects beside `actionRoll` and `sendRoll` (v1 never
  rolls them), in effect actions (v1 opens those from the chat roll button), on
  roll options and triggers (v1 opens those from the chat card of a posted roll) and in a source that also has an attack action roll (v1 passes
  the damage as the weapon of that attack, which a requested v2 roll does not carry; diagnostic code `v1-chat-damage`).
  The rule carries `presentation.noReport`, because v1 logs no report for a damage action. Task G2c: the source's first damage action is the
  weapon of its attack action rolls (`requestRoll.weapon`), which v1 opened again from the attack's chat Damage button by the source's name; an
  effect action's damage converts unless an attack carries it as its weapon (the pending-effect form still rejects with `v1-chat-damage`).
- Host forms (task G2c). `hostOwned` on a sheet action without `actionRoll` selects what v1's host does differently: its `damage` is rolled
  at once (fixed dice, else Proficiency dice or Spellcast dice times the count; `extraDice` rejects) as a `requestChatRoll` damage roll with
  the consequence `<type> damage. <description>`, its `sendRoll` is rolled alone (only `@total_proficiency` is substituted; base Evasion becomes
  the consequence `+{result} Evasion against this attack.`, else the report text is the consequence), a selected amount is added to its cost
  with `Selected N <resource>.`, and effects stack as on the host. `@amount` and `resourceRoll` beside it reject. A roll trigger's `damage`
  opens a `requestDamage {spell: true, critical: event.roll.critical}` unless fixed or host-owned (then the host form above), its `sendRoll`
  is the host form, its `resourceRoll` asks for the amount ("Stress to mark" / "Hope to spend") and rolls that many dice as fixed damage
  (magic unless typed), adding the amount to the cost, and `halfProficiencyDamage` is the `requestDamage` weapon form. Each such rule carries
  `presentation.noReport` and the `action` tag. `selectAmount.heal` clears the chosen HP after the steps instead of charging them.
  `hostRollAction` on an action roll pays only the cost and source uses (steps, report, uses and similar fields beside it reject); on a reroll
  trigger it is a host-applied `dualityDice reroll` of both dice. `deferSourceUse` is a deferred `use` of the source counter.
  `spellcastSuccessSteps` is an automatic after-roll rule `spellcast-success` of the domain card on its own successful Spellcast action roll
  (difficulty `spellcastDifficulty`, required), with host stacking and no report. The host reads these v1 fields only through
  `SourceAutomation`, refusing or skipping v2 sources (`hostAction`, spell success steps, chat-benefit actions).
- `selectAmount` and roll-option `quantity` use the D1 amount surface and bind the selected value as
  `results.amount` or `results.quantity`. Supported action amounts select Hope, Stress, Armor, HP or a
  declared source resource; quantity supports Hope, Stress or a declared source resource, including
  inline quantity, scaled costs, ordinary roll modifiers and dice counts. Action selection cancellation
  cancels the rule before confirmation. Range failures use v1's resource-specific blocker.
  `selectAmount.store`, `base`, `addToRoll` and `heal` remain unsupported.
- `actionRoll` uses the requested-roll surface; explicit traits plus the v1 `highest`, `spellcast` and
  `beastform` aliases are resolved from the character sheet. `hideSpellcast` and a spellcast
  `actionRoll` both suppress prose-derived casting controls. The actual sheet retains pre-click
  availability, labels, feature/card/action identities, amount-before-confirmation order and reporting.
  Action-roll plus damage workflows remain unsupported.
- `costConditions` uses existing sheet predicates and ordered per-resource replacements, not a
  progression lifecycle. All resulting costs are evaluated against the pre-payment snapshot before
  any resource is spent. Inherited option/trigger combinations and conditional costs containing
  unsupported amount placeholders still reject at the original path.
- Action `table` outcomes must cover every possible total. The converter keeps the v1 ordering by
  applying action steps before the selected outcome's steps, and the report reconstructs the rolled
  dice expression and outcome text.
- `diceByFeature` and `diceConditions` preserve v1 replacement order: the last matching variant
  replaces the previous dice, even when there is no base `dice`. Sheet-condition dice replacement
  precedes its die-size override; a die-size-only condition does not create missing dice. Conditional
  counts and die sizes use generic sheet/feature conditions, not feature-specific runtime logic.
- Martial stances (task F2). `Automation.stances` declares the source's `state.knownStances` (a string array, seeded from
  the sheet's legacy `knownStances`). A `shiftStance` action of the same source becomes, after its gates, costs and
  uses, a `require` ("Choose a known stance from your tier or below."), a `choose` of the stances whose name is known and
  whose tier is at most `actor.tier`, for a `chooseTrait` stance a second `choose` of the Damage bonus trait, and a
  `setMode` of group `stance` (mode ID = the stance name, which must be a local ID and equal its effect's name) whose
  effect is the stance effect until the end of the scene, plus the chosen trait's `roll: "damage"` `traitValue` modifier.
  The mode effect ends on `damage.after` with `event.damage.amount > 0 && event.damage.severity >= 3` and on `hp.marked`
  from damage (`event.marked.damage`) with all HP marked, the two v1 drop rules (v1: `!negated && final >= 3`; the event scope has no negation flag, so the
  damage.after producer reports a negated hit with `amount` 0, as v1's damage result does). The
  [effect lifecycle](#effect-lifecycle-g3a) (G3a) runs these end conditions. The report is `Shifted into
  <stance>[ (<trait>)]` under the source's name (`texts.reportTitle: "{source}"`; v1 always wrote "Stance Fighter",
  the shipped feature's name) with `presentation.explicitReport`. A `refocus` action becomes a roll of
  `max(0, Instinct)` d6, `change set` of the `focus` pool to the highest face (0 without dice) and v1's report line under
  "Refocus". Both actions reject any other action field beside them; a `shiftStance` action of a source without stances
  rejects (`v1-reference`). Differences from v1: the stance and trait are two choices (v1 shows one dialog with the
  stance text), the v1 dialog's section that saves missing stance choices of an existing character has no v2 form, and v1
  also drops a stance that is no longer known or above the character's tier, which v2 keeps until it ends. An effect's
  `damageTypeChoice` (the Otherworldly stance, formerly found by name) becomes `damageRules {typeChoice: true}`. The
  weapon damage dialog shows the physical/magic selector when an active passive v2 `damageRules` step has `typeChoice`
  (`passiveDamageTypeChoice`; a weapon's own rules only for that weapon, any other source's for every weapon, as v1),
  and damage rules that only carry `typeChoice` add no damage pool.
- Generated weapons and critical melee (task F4). `Automation.unarmedWeapon` (a weapon template without a trait; `name`, `slot`,
  `range`, `damage`, `damageType`, `hands` and `tier` are required, other fields reject) becomes the passive rule `unarmed-weapon`: a
  `state unarmedTrait` (`string`, initial the highest trait total, first in trait order on a tie; the sheet's legacy `brawlerTrait`
  seeds it, task B) and a `generatedWeapon` with `trait: {state: "unarmedTrait"}` and one own step, `modify evasion 1`: v1's
  hard-coded "I Am The Weapon" effect (+1 Evasion while it is the only active weapon) becomes data. `Automation.criticalMelee {hope,
  stress, proficiency}` (whole numbers from 0 to 100) becomes `critical-melee-reward` (an automatic after-roll `attack` rule,
  condition `event.roll.critical && lower(event.roll.weaponRange) == "melee"`, one `rollReward` of the nonzero amounts) and
  `critical-melee-damage` (a hidden automatic before-roll `damage` rule, condition `lower(event.roll.weaponRange) == "melee"`, one
  `outgoingDamage {proficiency, critical: true}`); zero amounts emit nothing. The host's two v1 reads (`criticalMeleeReward` for the
  claim and the Glancing Blow damage check's critical Proficiency) go through `SourceAutomation`; the latter adds a v2 source's
  critical-only `outgoingDamage` Proficiency of its automatic damage rules, without a range check, as the v1 read does. Differences
  from v1: v2 has no "I Am The Weapon" effect on the sheet's effect list (the Evasion breakdown keeps the label, the feature's name);
  a v2 trait choice commits through the commit path (Online Play), where v1 edits the sheet field; after equipping and unequipping
  another weapon an unchosen v2 trait defaults to the then-highest trait, where v1 restores its first default; several v2 reward
  rules add up, where v1 takes the first `criticalMelee`; the v2 reward follows the browser's melee check, which counts a companion's
  melee attack, as the v1 browser label did (the v1 host checks the stored roll's weapon). An older host ignores `bonuses` and grants
  the standard reward only.

Unsupported fields/combinations fail at their original field path, including unimplemented
preparation/consumption workflows,
creation/progression, attachments, specialized features/handlers and complex action-roll-with-damage,
rest or mitigation workflows. Numeric
strings or old formulas are accepted only where their v1 meaning is known. Ambiguous mixed modifier
targets, inert/conflicting fields and duplicate IDs are errors. Expanding the converter requires a
lossless fixture; do not approximate behavior to make the maintained catalogs pass.

The maintained-field-by-field mapping (including each remaining owner) is generated in
[`AUTOMATION_V2_INVENTORY.md`](AUTOMATION_V2_INVENTORY.md). Fields whose conversion D2 delivered
are listed as `A2 (converted in D2)`; this keeps the "only converting fields are A2" invariant without
deferring work to the finished A2 task. D2 is still incomplete: every remaining `D` row (trait choices, outgoing action damage (`damage`, `chatDamage`) and the roll option and trigger forms of `resourceRoll`, `hopeDice` and `sendRoll`) rejects at its original path. The roll-option `selectAmount`, `confirm` and `actionRoll` overrides,
which v1 ignored, are D2 work too. D2 converts them as documented no-ops, or removes only the inert
field. The entry must not be removed. The coverage test loads every
automation-bearing maintained entry independently, names each unsupported entry and owner on
failure, and enforces a monotonic floor of **994/994** converted entries (up from the reviewed
566/994 baseline, 592 after D2-c1, 610 before G2a and N2, 627 after both, 629 after F3's partial merge, 635 after G2b, 640 after G2d's partial merge, 679 after G2c, 700 after G3a, 703 after G2e and G3f, 705 after G3d's partial merge, 706 after F4, 740 after G3e, 758 after G3b2, 762 after G3h, 763 after G3c, 765 after K5, 767 after I3 and H1, 769 after I5, 774 after I4b, 775 after I7, 779 after J0, 783 after K2, 817 after L1, 818 after J3, 823 after J4, 833 after L2a, 836 after J2, 837 after K3, 844 after K1, 846 after J1, 849 after K4, 851 after I8, 875 after L2b and F3's completion, which converted nothing new: the floor stays 875, 887 after K7, 904 after L2c, 912 after K8, 928 after RD1, 931 after G3x, 935 after K9, 938 after L3, 944 after RD2, 955 after RD4, 957 after J5, 965 after RD5, 966 after I6, 977 after RD3, 978 after Z3, 982 after Z4, 987 after Z1, 992 after Z2, 994 after Z5). The 994 total (`automationEntries`) is pinned by the same test; removing or
de-automating entries to raise the ratio is not allowed. A conversion counts only when the whole entry's
automation converts; unsupported or ambiguous sources remain visible through `loadCatalogSources`
and are never silently approximated.

Remaining D2 work: trait selection waits for task O to fold v2 passive modifiers into derived values; the other items are
effect-owned option/counter integration (including `EffectDef.counter`), outgoing feature/weapon damage requests (`ActionDef.damage`).They need generic UI/runtime contracts, not Brawler-specific ownership or edits to an already-posted attack. G2 retains
posted-roll transactions, host claims and host-generated chat follow-ups; G3 the host effect/resource lifecycle;
J Sorcerer/Mutagen effect-choice work (RD4 delivered L2's Doomsday scar/core-state integration). The converter's `v1-reference`
rejections (cross-source or undeclared resource pools, external `@value` bindings and source-tag roll selectors)
have no field of their own; the coverage test assigns them to task N. N1 defines the v2 targets for the pools and
bindings ([Shared and cross-source pools](#shared-and-cross-source-pools)); N2 converts them, so `v1-reference` remains
only for selectors no identity mapping covers and for an effect counter shown for another source's effect. See the bounded backlog in
[`AUTOMATION_V2.md`](AUTOMATION_V2.md).

### F3 completion

F3's two open rows, `Automation.unarmedWeapon` and `Automation.criticalMelee`, were delivered by F4 (generated weapons, `rollReward`, critical-only `outgoingDamage`; see the F4 paragraph above). F3's verification found no catalog entry still carrying either field (the coverage test names no entry owned by F), the host reads of `criticalMeleeReward` and the critical Proficiency already go through the P4 accessor, and the F4 browser parity tests (`f4-parity.test.ts`) and host tests (`GeneratedWeaponHostTest`) cover both live. The host's `check`/`advanceEffect` reads stay on the v1 feature-action path only for legacy v1 sheet rows, because no maintained catalog entry carries either field any more; converted sources run through the v2 batch path (R1/R2). The floor sentence below is unchanged: the measured count stays 875/994.

### G3x: remaining claim and feature-action rows

Delivered after G3b2/G3c/G3h: three entries convert (floor **931/994**, 928 before, after RD1): the Druid class entry, Rejuvenation Barrier and
Spectral Mist.

**`trigger.opens` (v1 `ChatBenefit.featureAction`).** A claim trigger may carry `opens: {effect, feature, rule}`: `effect` is the key of
an effect the claim rule's own `applyEffect` applies, `feature` the index in that effect's `features` (0-31) and `rule` an action rule
of that feature's automation that is offered on the sheet (`visibility` not `chat`); the validators (TS `opens`, Java `opens`, shared
conformance fixtures `G3x: ...`) reject any other reference with code `reference`. Once the claim was applied (`V2Claim.run` resolves
`claimed` with an `open` callback), the card's button handler starts it without holding up the card: the claimant's sheet takes its
newest instance of that effect, the nested source `effect:<id>/feature:<index>`, and runs the rule as its row's button does
(`v2RunAction`), so its action roll, costs and `endEffect` are the feature's own. A sheet that does not hold the effect yet (the
host's answer is still on its way) shows "<effect> is ready. Open its effect on your sheet to use its action." (v1 said "Cannonball is
prepared... to make the throw"; the wording is generic). The host does nothing with `opens`: it validates and stores the claim rule
with the report, as for any claim rule. v1 finds the feature by name among all active features of the sheet; v2 only in the effect the
benefit applies (Cannonball is the only catalog use). The converter rejects (`v1-reference`) a `featureAction` that names a feature or
action the benefit's own effect does not grant. A feature's own effects are linked to a Beastform only for its action rules
(`linkFormFeatures`), never for claim rules, so Cannonball's effect on the ally does not require the ally to hold the form.
Consequently every Druid Beastform category converts, including Armored Sentry.

**Claim stacking (carried item D2-b).** The converter no longer rejects an effect that both a claim rule and another rule of the source
apply. A claim's effect is already keyed per inviting character (`sourceKey` `claim:<actor>:<key>`, G3b2), which is exactly v1's
separation: v1's host removes, before a claim applies an effect, the claimant's effects of that name with the caster's `sourceActorId`
and an empty source key (the same caster's earlier claim only), the source's own host-run action removes by its own key (`replaceSource`),
and a browser action or trigger replaces by name (`replaceKey`). So the three stackings need no new primitive: the claim keeps
`replaceSource`, the own host-run action `replaceSource` with its own key, the browser trigger `replaceKey` (which also removes a
claimed effect of that name, as `addEffect` does). Tests: `g3x-claims.test.ts` (conversion, runtime operations against v1's
`addEffect`) and `AutomationBatchG3xTest` (host path: the claim stays beside the claimant's own cast, replaces only the same caster's
claim, another caster's stays; a skipped removal is a 409). Accepted difference: v1's `addEffect` removes only the first same-named
effect, v2's `replaceKey` every one of that key.

**Still open (named blockers).** `requestRoll {record}` / `castTokens` / `spentTokenDamage` (Unleash Chaos): not built here; the
entry is also held by `ResourceDef.session` (rest files, RD1/RD5), so no catalog row would move. Proposed design: a step field
`requestRoll.record {name: NumberValue}` carried on the roll as tags (`v2record:<name>:<n>`, the transport `v2weapon:` already uses,
no host change), read by after-roll rules of the same source as the typed `event.roll.recorded.<name>` (names typed from the source's own
`requestRoll` records in both validators). `unloadedWeapon`: no catalog user, needs a generic weapon block read by both attack
blockers (unchanged). `RollOption.chatBenefits`/`allowSourceOwner`: v1 never reads them; no catalog user, still rejected. Rows owned
by G3/D2 that remain `no` are exactly these. (Task Z4 built the record primitive, as `rollRecord`; see the next section.)

### Z4: remaining entries

Task Z4 converts four of the last six blocked entries with three reusable extensions and no registered handler. Floor
**982/994** (978 before Z4, after Z3): Reservoir Plate, Valorstone, Hideous Retribution and Unleash Chaos convert and are rewritten
in the maintained catalogs.

**Extensions** (each in `schema.ts`, the JSON Schema, both validators where a constraint applies, and the shared conformance fixtures):
- *Event `armor.cleared`* (`event.armor {requested, cleared}`): every Armor clear of a character runs its equipped armor's
  `armor.cleared` rules. Only armor may hold one, never an effect (code `context`, "An armor.cleared rule runs only from armor, not from
  an effect"), and its steps are literal changes of HP, Stress or Hope only (`isLiteralTrackChange` without the Armor track; code
  `context`): an Armor change would clear Armor again, and the host reads the rule on the sheet before the clear's rewards, so the
  rule never depends on the clear's own result beyond `event.armor`. The producers: the code-owned clears through `armorOverflowHope`
  (engine.ts: damage rewards, rest repair, v1 actions; `armorCleared` in lifecycle.ts applies the rules, and names a rule that cannot
  run, for example an armor that is not a runnable v2 source, in a report line instead of dropping it), the v2 runtime's `change
  clear` of the acting character's Armor track (`Execution.armorCleared`, staging the changes as ordinary operations of the run), a
  workflow's `change clear` of ANOTHER character's Armor track (the host runs that character's armor rules on its sheet in the same
  batch, `AutomationBatch.targetArmorCleared`, with the requested and cleared slots of the applied operation, and adds "<name>:
  <line>" to the batch's reports; the browser holds no other character's sources), and the host's own clears
  (`OnlineSessionServer.armorOverflowHope` and `overflowGain`, through `ArmorFeatureRules.armorClearedSteps`, which evaluates the
  condition with `PassiveStatFold.eventCondition`). The report line names the armor's feature, else the armor ("Overflowing: gained 1
  Hope.", v1's line); `RuntimeSource.label` carries the feature name of an armor or weapon row for it. A later operation of the same
  batch on the target's Hope reads the value before the host's gain (409), as for any host-applied change.
- *Action trigger `offer: "allyDamage"`*: the action is also offered on another character's incoming-damage chat report (the chat
  card's `incomingReactionButtons`, after v1's reactions), titled by its chat button text, disabled by its blocker, and run as from its
  row (`v2AllyDamageReactions`, `bus.v2AllyDamageReactions`). This is the explicit identity mapping of v1's `incomingDamage` roll-trigger
  selector, which is not a roll tag. Each action is used at most once per damage report and character: its button is disabled once
  started (a run that throws before anything is posted re-enables it). The memory is the client's (this session), since the report is
  a chat message without a host claim; v1 kept no limit at all.
- *`requestRoll.record {name: NumberValue}`* (1-8 names, local identifiers): the run evaluates each to a whole number from 0 to
  1000000 and the roll owner tags the posted roll `v2record:<name>:<n>` (the `v2weapon:` transport; the host stores tags as they
  are). After-roll rules read it with the expression function `rollRecord(roll, "<name>")` (a literal name; 0 when the roll carries
  none), which is outside the host evaluation subset (the host evaluates no posted roll's records). The function form replaces the
  G3x proposal's `event.roll.recorded.<name>`, which would need open-keyed record types. The host never evaluates `rollRecord`:
  Unleash Chaos's damage rule posts its chat roll from the sheet (`requestChatRoll`, folded out of the batch) with the recorded
  count, the after-roll run's batch carries only its per-roll claim, and the host keeps the cast roll's tags as posted. So the spend
  applied is the cast's own record, never the current pool (OnlineSessionServerTest
  `liveV2UnleashChaosRefillsItsTokensOnANewSessionLikeV1`); the count is client-trusted like every roll result.

The attachment code reads a v2 item's `attach` step (`attachmentDef`) and merges a v2 attachment's automation into its gear's v2
automation as v1 merges list fields, field by field: `rules` and `notes` are appended (gear first, then each attachment in order);
`texts` and `presentation` keep the gear's fields and take only the fields the gear lacks from the attachment; every other field
keeps the gear's value when it has one. The attach blocker refuses mixing a v1 and a v2 block, or two rules of one ID; a v1 block
without content (`{}` or only empty lists; no maintained gear has one) counts as no automation, so the attachment's v2 block replaces it. Before Z4 an
attachable item holding its v2 (rewritten) automation offered no Attach control, since only v1's `automation.attach` was read.

**v1 conversion.**
- `overflowHope: n` (armor only; 0 converts to nothing; a negative or fractional amount is rejected, since the browser gained it as a
  loss and the host ignored it): rule `overflow-hope`, `armor.cleared`, condition `event.armor.requested > event.armor.cleared`, a
  literal `change gain` of n Hope.
- An attachment's `mitigation`/`conditionalMitigation` (Valorstone) converts like any source's (`v1-attached-mitigation` is gone); its
  `damage.before` rules reach the armor's damage dialog through the merge, and the host reads them from the stored armor copy as v1 read
  the merged v1 options.
- A roll trigger `on: "incomingDamage"` (only with `audience: "ally"`, an `actionRoll`, the fields `id`, `label`, `texts` and the button
  text of the `actions` entry of the same ID, which v1's button runs) becomes `offer: "allyDamage"` on that action rule.
- `castTokens {resource, sides}` (only on a `hostRollAction` with `actionRoll`; `sides` is never read by v1; no `cost`,
  `costConditions` or `selectedAmount` beside it): a leading `require` ("Not enough <resource>"), `requestAmount` "Chaos tokens to
  spend" (1 to the pool), `spend` of the amount, and the action roll with `record {tokens: results.amount}`. `spentTokenDamage
  {sides}` (only on a host-owned trigger without `damage`): v1's fixed magic damage roll of `rollRecord(event.roll, "tokens")` dice
  after a `require` of at least one token ("This cast has no spent Chaos tokens.").

**Differences from v1.** Unleash Chaos's damage button is disabled with v1's refusal text for a cast without recorded tokens (v1 showed
it and refused on click). The cast roll is posted by the sheet and its token spend commits after it (F1b), where v1's host posted and
paid in one request. A v2 attachment cannot join a v1 gear block (refused visibly; v1 merged them).

**Not converted (named blockers, Z4 re-checked).**
- Invigoration (`splendorAction: "invigoration"`): a cross-actor use restore. Proposal: a `restoreUse {prompt, target?}` step offering
  the spent limited uses (v1 `usage` and v2 counters) of the acting character and of each host-linked actor (the `linkedActors`
  projection then carries each actor's spent uses with the source name and text, as `SplendorActions` lists them), emitting a
  `restoreUse {actor, key, used}` batch operation that the host applies to that character's live sheet only from a rule that declares
  the step (409 when the use is no longer spent). The Hope dice then convert as data: the host-owned action's `resourceRoll` becomes a
  plain `requestChatRoll {spent: "Hope"}` tagged with the action, because the source's restore trigger reads its faces (`containsDie`),
  not a card-name check.
- Zone of Protection (`splendorAction: "zone"`, `protectionZone` mitigation, `resetValue`): the allies' mitigation reads and advances a
  value the caster's sheet holds (the shared Protection die, 1 to 6, the zone ending above 6). Path: task Z1's recipient pool binding
  (`bindPool {actor: "source"}` with its host-kept mirror, built for the Witch talisman rows; not merged when Z4 finished): the claimed
  effect binds the caster's Protection pool, its `damage.before` rule reduces by it and advances it, and its `while` ends it above 6.
  No second mechanism is to be built; Zone converts on Z1's binding once that merges.

**Parity.** `z4-remaining.test.ts` compares each entry with its archived v1 original: Overflowing over every code-owned clear (400
random clears, rest repair, v1 actions, Valor-Touched damage rewards) and the runtime's clear (staged Hope and line), Valorstone's
attach blocker and its Resilient option over 200 random damages, Hideous Retribution's conversion rules, and Unleash Chaos's cast
(amount, spend, tags, blocker) and damage (count per recorded tokens, refusal, failed cast). `domain-card-view.test.ts` and
`rollbuttons.test.ts` run Hideous Retribution's ally reaction from the chat card to the posted reaction roll. The runtime's batches are
pinned in `z4-batches.json` and replayed by `AutomationBatchZ4Test`, which also checks the host's `armor.cleared` read against v1's
`overflowHope`; `MitigationRulesTest` reads Valorstone's attached option on the armor like v1's; `OnlineSessionServerTest` runs the live
Reservoir Plate through the incoming-damage rewards and refills the live Unleash Chaos on a new session. The v1 host tests of Hideous
Retribution and Unleash Chaos drive v1-only endpoints and are pinned to the v1 catalog (`V1_ENGINE_TESTS`). Additive wire changes
only (roll tags); `OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION` are unchanged.

### Z5: last entries

Task Z5 converts the last two blocked entries with one reusable step and two small extensions, and no registered handler or feature
name. Floor **994/994** (992 before Z5, after Z2): every maintained automation entry converts; Invigoration and Zone of Protection
are rewritten in the maintained catalogs (`SPLENDOR_BLOCKERS` is empty).

**Extensions** (each in `schema.ts`, the JSON Schema, both validators where a constraint applies, and the shared conformance fixtures
`Z5: ...`):
- *Step `restoreUse {prompt}`* (an action or after-roll rule, code `context` "restoreUse requires an action rule or an after-roll
  rule"): the player picks one spent limited use of the acting character or of another character with a host-linked copy, offered
  as "<character>: <feature> (<used>/<max> used, <period>)" (the acting character's first), and the run emits `{type: "restoreUse",
  source, holder, key, used, name, actorName}` and lowers the staged listing; no spent use fails with v1's "Choose a feature with a
  spent limited use.". The listing is the new `spentUses` of a host-linked copy (`LinkedActors`, `linkedSpentUses`): v1's Splendor
  listing (`splendorLimitedFeature`) of every v1 `usage` entry and v2 counter of a rest, scene or session period, keyed as v1 keyed
  them (`v2:<source>/<counter>` for a counter), with the source's name, the uses spent and their maximum, without the text (at most
  200; a DM-managed effect's use is never listed, so its name stays private). A copy's `spentUses` go only to the character's own
  player and to players of a character holding a source with a `restoreUse` step (`linkedActorsMessage(player)`,
  `holdsRestoreUse`: its own automation or a domain card's catalog automation); every other player's copy leaves them out. Only
  the changed character's copy is rebuilt on a change, as before. The sheet's own uses are read from its own copy
  (`v2SelfUses` -> `V2SheetOptions.selfUses` -> `sheetContext({selfUses})`); `ActorSnapshot.spentUses` is not readable by
  expressions. The batch (`AutomationBatch`, operation `restoreUse`) loads the holder's saved sheet (`automationBatchTargetIds`; 403
  for a disabled or sheetless character), accepts the operation only from a rule of the run's source that declares the step (403),
  never in a claim (400), and refuses it when the live sheet no longer shows the listed uses spent (409, "That limited feature use
  changed while this workflow was running") and a use of a DM-managed effect (403); it then lowers that use by one (`SplendorActions.restore`, v1's restore). The report
  line is "<character>: restored one use of <feature>".
- *`presentation.explicitReport` on after-roll rules* (TS and Java validators, message "explicitReport must be true and only applies
  to action and after-roll rules"): an after-roll rule may report only its own `report` lines, as an action rule may.
- *Claimed effects bind the inviting character's pool*: a claimed effect's `sourceKey` is `claim:<inviter>:<source>` (G3b2); the
  host's `LinkedGrants` reads its `bindPool {actor: "source"}` binding at that source of the inviter (`sourceBindings`), so its
  mirror holds the inviter's pool and its drops are spent there (Z1's mirror, unchanged otherwise).
- *`display` on `resource` and `bindPool` steps* (a number value, TS and Java validators and the JSON Schema, conformance fixtures `Z6: ...`;
  presentation only): the number the sheet shows for the resource instead of its stored value, in a read-only field (a displayed value
  cannot be set by hand). `ResourceView.shown` carries it and `ResourceView.value` stays the raw value that costs, rules and
  availability read. A `bindPool` with a `display` is listed too, under its `label` (else the pool ID): it is the holder's field for a
  pool the holder does not declare; a binding without `display` shows no field, as before. A binding of the applying character's pool (`actor: "source"`) is not listed on that character's own sheet (`RuntimeContext.ownActor`, from the sheet's `actorId`), where the character's own resource already shows the pool, so a caster who joins their own zone sees one field.

**v1 conversion.**
- `splendorAction: "invigoration"` (a roll trigger, beside `containsDie` and `usesSource`): the trigger's steps are one `restoreUse`
  ("Restore one spent limited feature use"); its `containsDie` remains the trigger's condition on the posted roll's faces.
- A host-owned action's untyped `resourceRoll` whose faces a roll trigger of the same card reads (`on:
  "featureAction:card:<this card>:<action id>"` with `containsDie`; `sides` must be 6 and `bonusPerDie` absent, as v1 rolled
  `<amount>d6` alone): v1's host rolled that roll as plain dice by the card's name; v2 asks the amount (1 to the Hope held), posts
  `requestChatRoll {count: results.amount, sides: 6, action}` (a plain roll without `spent` or damage: tagged only
  `featureAction:<card>:<action>`, which the trigger selects, plus `v2plain`, so v1's card-named roll context of Invigoration in
  rollbuttons.ts (`rollContext`, which treats v1's host roll as damage dice) leaves it alone) with v1's card lines "Selected N hope. <report text>" as its
  `consequence`, and pays the amount. A typed one, or one no trigger of the card reads, still rejects (`v1-unsupported`; v1 rolled
  it as damage for every other card). No catalog entry has another.
- `splendorAction: "zone"` (after the card's own Spellcast success, as v1's host checked): the source's use, then `change set` of
  the card's pool `protection` (which must be declared with max 6; `v1-reference` otherwise) to 6, the marker effect "Zone of
  Protection source" (until the long rest, `replaceKey` as v1 replaced it by name, lasting while the pool holds a step), v1's line
  "Zone of Protection activated with Protection 1. Allies in the zone can join below." (`explicitReport`) and the invitation of the
  claim "Join Zone of Protection" (`allowSourceOwner`, v1's). The claimed effect "Zone of Protection" requires the marker of that cast
  (`requiresSourceEffect`, K9), binds the caster's pool (`bindPool {actor: "source"}`, Z1), lasts while it holds a step, and its
  optional, default-on `damage.before` rule spends one step, reduces the damage by `7 - steps` and reports v1's host line "Zone of
  Protection: reduced damage by N; increased the shared Protection value.". Z1's mirror can only be lowered by its holders, so the
  pool holds the zone's remaining steps (6 at the cast) rather than v1's rising value: the Protection value 1 to 6 is `7 - steps`
  (the caster's resource and the claimed effect's binding both declare `display: (7 - steps) * min(steps, 1)`, so the card and the
  holders' effect show 1 at the cast rising to 6, and 0 without a zone, as v1 did),
  and the sixth use spends the last step, which ends the claimed zones and the marker, as v1 ended the zone above 6. The pool keeps
  v1's declaration (0 to 6, 0 after a long rest; 0 is no zone in both).

**Rest repair and `armor.cleared` (carried item Z2/Z4).** The resting character's own Armor clears in a rest (the dialog's Repair
move, a rest rule's `change clear` of Armor) already ran the equipped v2 armor's `armor.cleared` rules in the browser
(`armorOverflowHope` in rest.ts and rest-v2.ts, as Z4 said; Z2's note that only v1's `overflowHope` ran there was wrong), once per
clear. The host's rest request, which a rest with host work commits, does not run them again for the resting character (it trusts
the rest's sheet, as for v1's), but its rest check (`BoneValorRules.restGrantsHope`) bounded the Hope a rest may gain by Prepare
unless the armor held v1's `overflowHope`, so such a rest was refused ("The selected downtime moves do not grant that much Hope.")
when the live Reservoir Plate's rule gained Hope. It now also exempts an active armor with an `armor.cleared` rule that gains Hope.

**Differences from v1.** A zone use is committed with the damage's sheet save (the holder's mirror drop, settled
on the caster's pool) where v1's host advanced the value in the damage's own transaction; two allies applying the zone from the same
stale value can both reduce by it (v1 refused the second, "Protection changed. Reopen incoming damage."), and a drop the caster's
pool no longer holds is refused. The caster's marker is removed by the last step (and by the long rest), as v1 removed it.

**A v1 zone across the change.** Until the one-time data migration runs, a zone v1's host started keeps v1's meaning beside the v2
card: its caster holds v1's marker (`protectionZoneSource`, no key) and the rising value, the allies hold v1 zone effects
(`protectionZone`), and v1's host path still advances, reconciles and ends them (the v2 card reads none of them); a v2 cast replaces
v1's marker by name, which ends the v1 zone and its effects visibly. The migration (`endProtectionZones` in data-migration.ts) ends
an active v1 zone instead of letting the v2 card read its value as remaining steps: it removes the caster's v1 marker and every v1
zone effect and sets the pool to 0, each reported as a finding, and the verification accepts exactly those changes.

Invigoration lists only characters with a host-linked copy (the caster's own uses from its copy),
without the features' text; offline it has nothing to restore (v1 required the host too). Its restore report line follows the v2
runtime ("Ally: restored one use of Second Wind" for v1's "Ally: restored one use of Second Wind."), titled by the trigger's label.

**Parity.** `z5-last-entries.test.ts` compares both entries with their archived v1 originals: the conversion and the plain-roll
rule's rejections, the zone's cast (use, steps, marker, line, invitation and batch), the claimed zone's damage over four amounts and
all six values against v1's host-made zone effect (HP marked, severity, v1's host line, one step spent per use) and its end after the
sixth, Invigoration's Hope roll (amount, Hope paid, plain d6 dice, v1's card lines, the trigger's tag and face gate), the restore
(the offered listing, the operation, the staged listing, the line and the batch) and its failure without a spent use.
`OnlineSessionServerTest.liveV2ZoneOfProtectionClaimsSpendTheCastersStepsAndEndAfterSixUses` runs the live zone through the server
(cast batch with a posted roll, the recorded marker, claims by an ally and the caster, six damage saves settled on the caster's pool,
the end of every zone and the marker, the spent use), `liveV2InvigorationRestoresAnAlliesSpentUseListedInItsHostLinkedCopy` the
live restore (a bystander's copies without spent uses, the restorer's listing without the DM-managed effect, 409 stale, 403 a
DM-managed use, 403 undeclared, 200, 409 replay), `anActiveV1ZoneKeepsV1sRisingValueBesideTheLiveV2CardUntilItEndsOrIsRecast` the
interim before the migration (v1's rising value through its end, and a v2 cast ending a v1 zone),
`restRepairGainsLiveV2ReservoirPlateHopeOnceLikeV1` the rest check with the v1 and live armor, and data-migration.test.ts (an active
v1 Zone of Protection) the migration's end of a zone on the caster's and an ally's sheets. The v1 host tests of Invigoration's
live-counter restore and of Zone of Protection drive v1's feature endpoint and are pinned to the v1 catalog (`V1_ENGINE_TESTS`).
Additive wire changes only (`spentUses` of a host-linked copy, a batch operation); `OnlineProtocol.VERSION` and
`RemoteCompatibility.VERSION` are unchanged.

Run the focused foundation checks with `npm test -- automation-v2` in `web`.
Build/resource validation follows the browser contract in [`ARCHITECTURE.md`](ARCHITECTURE.md#browser-resources-and-validation).
