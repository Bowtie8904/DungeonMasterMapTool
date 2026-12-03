# Daggerheart data format

`dmmap-daggerheart/*.json` is the maintained Daggerheart catalog and source of truth. Edit these files directly
when correcting data or adding entries; there is no in-app catalog editor, converter or source-export dependency. The folder is configured
with `online.daggerheartDirectory`. The host serves it at `GET /api/compendium` and
`GET /api/compendium/{category}`.

Windows batch and CI app images include all nine catalogs in `app\dmmap-daggerheart`,
beside the packaged JAR and default settings file. These are editable files, not JAR resources;
keep this folder when copying the application. Standalone JAR distributions still need the catalog
folder beside their settings file, or an explicit `online.daggerheartDirectory` path.

Each file: `{ "format": "dmmap-daggerheart", "version": 1, "category", "label", "entries": [] }`.

Automation comes in two formats, chosen per automation block (per *source*): a block with its own `rules` array is
**v2**, any other block is **v1**. Both run live, in the browser and on the Online Play host, and one envelope may mix
them; the envelope stays `"version": 1` until the last maintained source is v2. Since automation v2 task R3, every
maintained entry whose automation fully converts is stored as v2 (see [v2 automation](#v2-automation-rules) below);
the rest keeps the version-1 model described in [Automation block](#automation-block). The
[Daggerheart automation v2 contract](AUTOMATION_V2.md) and its [technical schema reference](AUTOMATION_V2_SCHEMA.md)
define the v2 JSON Schema, validator, runtime and the conservative v1 converter, plus the migration backlog.
Unsupported or ambiguous v1 automation is rejected by the converter rather than approximated; such an entry stays v1.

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
Weapon `automation.tokenLight: "torch"` grants light to actor tokens while equipped. Configure its
values with `automation.tokenLightSettings` in `weapons.json`; in v1 form the torch values are:

```json
{
  "tokenLight": "torch",
  "tokenLightSettings": {
    "rangeTiles": 6,
    "color": "#FFB35C",
    "brightness": 1,
    "flicker": 0.22,
    "flickerSpeed": 1.4,
    "castsShadows": true,
    "revealMode": "WHILE_LIT"
  }
}
```

The maintained Torch entry is v2 (see [v2 automation](#v2-automation-rules)): a passive rule with one
`{ "type": "tokenLight", "preset": "torch", "rangeTiles": 6, ... }` step carrying the same values.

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
the class feature's `unarmedWeapon` automation and requires no other active weapons.

## Item artwork

Catalog entries accept optional `image` metadata:

```json
{ "id": "example", "name": "Example", "image": "/item-icons/lorc/standing-potion.svg" }
```

Choose an existing bundled icon from `web\public\item-icons\<author>\<name>.svg`.
Catalog validation checks the path and bundled resource; remove the field or leave it empty for no artwork.
Only `/item-icons/<author>/<name>.svg` paths with lowercase letters, digits and hyphens are accepted:
no external URLs, filesystem paths, SVG markup or traversal. To bundle additional icons, copy the
selected SVGs into that public folder, update its attribution, rebuild `web`, and run `mvn process-resources`.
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

Edit the JSON files directly with a text editor; the app has no general catalog editor. While hosting, the DM
compendium checks the catalog revision every few seconds and reloads after a direct edit. Keep each entry's `id`
stable: sheets saved since an entry was added link it by ID (older unlinked copies match its exact name), so
changing an ID detaches existing copies.

In the DM compendium, the copy button on armor, weapons, consumables and items rows opens a flat
customize-copy dialog (name, descriptions, numbers, dice) and appends the copy with a generated id and `variantOf: <base id>`;
effect names it creates get a " (New name)" suffix (hidden in the UI) so its buffs stack separately from the base item's.
It is a snapshot of the base. Customize copy is append-only: `GET/PUT /api/dm/catalog/{category}` serves only those four
catalogs, rejects requests that name an existing entry, requires `variantOf` to name an existing entry, checks the file's
content revision and replaces the file atomically. Other entries, file metadata, unknown fields and formatting are preserved.
The one exception is the automation v2 conversion of existing copies, `POST /api/dm/catalog/{category}/convert` (task Q2,
described under "Saved characters" below), which rewrites only the `automation` of `variantOf` copies and keeps a backup.
Player cookies and character-sheet DM grants cannot authorize it; it requires the loopback DM-compendium capability.

The compendium and customize-copy dialog explicitly theme all input types, text areas, dropdowns and placeholders,
including disabled fields, with contrasting light text on dark backgrounds in both browsers and the embedded DM view.

### Catalog validation

The host loads catalog files directly; nothing is converted. A file that is not valid JSON, is larger than 8 MB or lacks
an `entries` list cannot be used: sheet loads, saves and catalog-backed feature actions fail with an error naming the file and, for
JSON syntax, its line and column. Fix the file and reload. Other validation problems do not block loading; the host logs
`Catalog validation warning:` with the file, entry index, ID, name and field path, for example
`items.json entries[3] (id "torch", name "Torch"): automation.uses.max must be a whole number between 1 and 1000.`
Customize copy rejects the same problems before writing. To check every maintained catalog, run
`mvn "-Dtest=CatalogFilesTest" test` from the project root.

Validation requires the envelope fields above, entry IDs of 1-128 letters, digits, underscores or hyphens, unique IDs,
and names unique within a category (subclass stages may share a name). It also checks each category's required statistics,
bundled `image` paths, `tokenLightSettings`, list-shaped rule fields, action/resource IDs and labels, and `uses` limits.

### Live catalog links

Customize-copy writes emit an additive `catalogChanged` notification. Browser/DM compendiums reload their caches;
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
legacy copies and resolves renames, and hidden `_catalogFeatureId` feature/spell identities. They are still honored;
do not edit them by hand, and keep each `_catalogFeatureId` with its feature when moving it. A feature without one is
identified by its entry ID, list position and name, so renaming or reordering it detaches learned copies on existing
sheets; edit text and automation in place and add new features at the end of the list. Entry renames keep linked
counters; fields such as `requiresFeature` that explicitly reference a feature name still need their exact references updated.

No new setting or rail tool is introduced: hide/open access remains `online.compendium`, including the local API.
The optional notification and sheet metadata are backward-compatible; neither Online Play nor DM Link compatibility
versions change. Older clients can continue reading catalog files and saved sheets.

## v2 automation (`rules`)

### Which maintained entries are v2

An entry is v2 when the converter converts **every** automation source of the entry (its own `automation` and those of
its `features[]` and `spells[]`), exactly as the coverage test (`web/src/automation-v2/coverage.test.ts`) counts
converted entries. Those entries are written as v2 by a checked-in script; every other entry stays v1, byte for byte.
A few converting entries are deliberately kept on v1 because a live path still reads only their v1 form. The script
names each one with its reason (`HOLD_BACK_RULES` in `web/src/automation-v2/rewrite-catalogs.ts`); today these are the
items and consumables with a rest or downtime action (`timing: "downtime"`), because the rest dialog lists only v1
downtime moves until task L2.

Run the script from `web`:

| Command | Effect |
|---|---|
| `npm run automation:rewrite-catalogs` | Rewrites every converting entry as v2, restores held-back or no-longer-converting entries to v1, and updates the v1 archive. Deterministic and idempotent. |
| `npm run automation:rewrite-catalogs -- --check` | Writes nothing; exits 1 when the catalogs or the archive are out of date with the converter. |

`npm test` runs the same check (`rewrite-catalogs.test.ts`), so a converter change that makes another entry convert fails
CI until the script is rerun and its output committed. Rerun it after every conversion change.

The script keeps the v1 original of every source it wrote in
`src/test/resources/daggerheart/automation-v2/catalog-v1-sources.json` (file, entry ID, and the source within the entry by
its `_catalogFeatureId` or name, as in `/features/name=Kick/automation`, so reordering or inserting features is safe;
renaming a rewritten feature makes the script stop with an error until its record is renamed too) and regenerates
each rewritten source from it on every run, so the converter stays the single source of the v2 output. To change the
mechanics of a rewritten entry, either edit its v1 record in that archive and rerun the script, or delete the record and
then edit the entry's v2 block by hand (the script never touches a v2 block it has no record of). Text, artwork and other
non-automation fields of the entry are edited in the catalog as usual. Tests that exercise the v1 engine read the v1
originals through `web/src/catalog-fixtures.ts`.

### Writing a v2 entry

A v2 automation block is `{ "rules": [...], "notes"?, "texts"?, "presentation"? }`. It must not contain any v1 key; a
block with `rules` plus a v1 field (`modifiers`, `actions`, `uses`...) fails validation. Each rule is
`{ "id", "trigger", "condition"?, "label"?, "description"?, "texts"?, "presentation"?, "steps": [...] }`:

- `id` is unique within the block and identifies the rule's saved counters and claims; keep it stable once players
  have used the entry.
- `trigger` says when the rule runs: `{ "type": "passive" }` (declarations and reversible modifiers while the source is
  active), `{ "type": "action", "timing"?, "visibility"? }` (a sheet or chat button; needs a `label`),
  `{ "type": "roll", "phase": "before" | "after", "on", ... }` (roll-dialog options and after-roll chat buttons), and
  the event triggers listed in the schema reference.
- `condition` is a boolean or `{ "expr": "..." }` in the safe expression language (no JavaScript).
- `steps` run in order; a step can publish a result (`"as": "name"`) that later steps read as `results.name`.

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
stay), as v1 `group` does: `{ "key": "Channeling: Fire", ..., "stacking": "replaceKey", "group": "channel" }`. A player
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
[schema reference](AUTOMATION_V2_SCHEMA.md). The quickest way to author a new v2 entry is often to write the v1 form,
run it through the converter (the rewrite script does this for maintained entries) and adjust the result.

### Validation and errors

The browser and the host validate each v2 source on its own. An invalid v2 source fails only itself: the compendium
logs the file, entry ID, name and JSON Pointer of the problem, the sheet shows "Invalid v2 automation: ..." on the
affected row and refuses to run it, and every other entry keeps working. A v2 block in a version-1 envelope cannot call
catalog templates.

### Saved characters

Characters saved before an entry became v2 hold the old v1 copy of its automation and the v1 state it used (`usage`,
`resources`, effects). On load the host and the browser replace the stored copy with the catalog's v2 copy, and the
saved state carries over: spent uses become the v2 source's counters, character pools (`resources`) keep their values,
and active effects keep running with their token counters. Nothing needs to be done by hand. Rows that had no instance
ID yet get the same one on the host as in the browser. One exception: an equipment row (weapon, armor, item) that was
never linked to its catalog entry and whose automation differs from it is treated as a GM override, as before, and keeps
its own v1 copy; every row of a sheet the host has saved is linked. Characters and external catalogs that still hold v1
automation keep loading and running as v1.

A row that no catalog names at all (a card, feature or piece of equipment from a removed, renamed or external catalog, or
added to the sheet by hand) has no catalog copy to switch to. Since automation v2 task Q1, the browser converts such a row's
v1 automation when the sheet loads, as a whole (a grimoire with all its spells), and saves it. The host then reads the same
v2 copy. Its saved state carries over as above. A row whose automation cannot convert, or that uses a rest or downtime
action, keeps its v1 copy unchanged and runs as before; the browser console names it and says why. Custom inventory and Copycat's
borrowed card are not converted on load; effect instances are converted by the one-time migration below. The
[schema reference](AUTOMATION_V2_SCHEMA.md#stored-copies-q1) lists the rules.

Since task Q2 the host converts two more kinds of stored automation (see the
[schema reference](AUTOMATION_V2_SCHEMA.md#stored-copies-q2)):

- **DM effects saved before task K6.** A v1 DM effect on a character is read as the v2 effect the DM dialog builds today:
  same effect, same remaining and total uses. The character file switches to it on its next save. A DM effect with a damage
  mitigation preset, a penalty die or any other part v2 cannot represent keeps running as v1.
- **Customized copies.** When the DM opens the compendium, each v1 Customize-copy entry (`variantOf`) whose automation
  converts as a whole is rewritten as v2 in its catalog file, once. Two backups are kept beside the file. The first,
  `<category>.json.v1-original.bak`, holds the file as it was before its first conversion; rename it back to
  `<category>.json` to restore that version. The second, `<category>.json.v1-copies.bak`, lists the v1 automation of every
  copy ever converted, by entry ID, so a copy added and converted later can still be restored by hand. A copy that cannot
  convert stays v1; the compendium's browser console names it and says why. Maintained entries are never touched.

An equipment row's own override of a catalog entry (a row whose automation differs from the catalog copy it is linked to)
stays v1 even when the entry is v2, and keeps running as before.

### Migrating your data to v2

Converting saved v1 data is a one-time job, done with a command: a later version removes the v1 engine, and the app then
no longer reads v1 automation in saved characters or in the DM's catalog files. Run it once, after updating the app and
before that version. It needs Node.js and the project's `web` folder (run `npm ci` there once).

1. **Close the app** (a running host writes sheets while you migrate). If a campaign was open when the app last stopped,
   open it once and close the app again: the migration refuses a campaign with an unfinished sheet transaction.
2. **Dry run.** From `web`, run
   `npm run automation:migrate-data -- "<data folder>" --dry-run`, where `<data folder>` is the folder of the settings
   file, which holds `dmmap-campaigns` and `dmmap-daggerheart`. If you set `online.campaignsDirectory` or
   `online.daggerheartDirectory`, add `--campaigns "<folder>"` and `--catalogs "<folder>"`. Nothing is written. The report
   lists, per character and catalog file, everything that would change and everything that stays v1, with the reason and
   the owning backlog task, and whether each character verifies.
3. **Migrate.** Run the same command without `--dry-run`. It writes only after every check passed.
4. **Check.** Open each character once and look at it. Run the command again: it must say `Nothing to change.`

What it converts, through the same converter as everything else (rerunning it after an update picks up newer conversions):

- **Characters** (`dmmap-campaigns/<campaign>/sheets/<actor>.json`): rows no catalog names (as on load, task Q1); rows
  linked to or named by a catalog entry that is now v2, when the row's copy is unchanged or converts to exactly the
  catalog's copy (they take the catalog copy, as the host does on load); and stored effects: DM effects, the Vitality
  effect, the sheet edit mode's **Manual override** (its recorded changes stay, its Armor adjustment becomes a v2
  modifier) and every other applied effect, with where it came from (`sourceActorId`, and `sourceKey` mapped to the
  applying row's instance ID). Uses, pools, counters, effect IDs and `automationState` are not edited; the next load reads
  them into the converted sources.
- **The DM's catalog files** (`dmmap-daggerheart`): each v1 Customize copy (`variantOf`) that converts as a whole, exactly
  as the DM compendium does when it opens (task Q2). Only that copy's `automation` text changes.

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
every file back as it was (it first checks the backup files against the manifest and refuses if one was altered). If a write fails during the migration (for example the app still has a file open), the error names the backup folder and this restore command. A file changed since the migration (for example by playing) is skipped and named; add `--force`
to overwrite it with the backup anyway. You can also copy a file back from the backup folder by hand: the manifest lists
the original path of every backup.

**What the report can name, and what to do.**

| Report line | What to do |
|---|---|
| `NOT CONVERTED ... cannot convert (owner: L, L2, J...)` | A row, effect or Customize copy uses a v1 field no conversion exists for yet. It keeps working as v1. Rerun the migration after the update that converts it (the owner is the backlog task). |
| `Applied by "...", which is still v1` / `The v1 source "..." names this effect` | An effect tied to a v1 source stays v1 with it. It converts with that source in a later run, or simply ends at its duration. |
| `does not identify exactly one source with a v2 instance key` (owner Q) | An effect whose source character or row is gone, appears more than once (same name) or has no instance ID yet (open the character once in the app). Fix that, or remove the effect, or leave it to end at its duration. |
| `Equipment override of a v2 catalog entry` (owner M) | Equipment whose mechanics were edited by hand. Remove it and add the catalog item again, or keep it until task M decides. |
| `Linked to ..., which the catalogs no longer hold` | Restore the catalog entry (or remove the row), then rerun. |
| `Outdated copy of a maintained entry` | Your `dmmap-daggerheart` file is older than the shipped one. Replace it with the shipped file (keep your Customize copies, which are appended at its end), then rerun. |
| `An entry the shipped catalogs do not have` | Your own homebrew entry. The migration does not rewrite it. Convert it by hand (see [Writing a v2 entry](#writing-a-v2-entry)) or remove it. |
| `follows a catalog entry that is still v1` | Nothing to do: the row switches when its maintained entry is rewritten. |
| `VERIFICATION` | Nothing was written for that character. Keep the report and the character file for a bug report; the character keeps working as before. |

## Automation block

The rest of this document describes the version-1 automation model, still used by every maintained entry that is not
v2 and by external, older and customized catalogs.

### Summoner playtest metadata

The catalog includes Summoner and all three Necromancy/Theurgy stages from
[The Void, July 9, 2026](https://www.daggerheart.com/wp-content/uploads/2026/07/Summoner_Void_2026_07_09.pdf),
using original rules summaries. Starting values are 6 HP/10 Evasion, domains Blood/Splendor and
Spellcast Knowledge. Creation suggests Greatstaff, Leather Armor and the catalog-backed bottled-spirit
or mysterious-coins keepsake. Existing Blood cards are unchanged.

Circle tracking uses the generic grouped-resource metadata (`group`/`groupMax`) plus action/trigger
`requiresResource`/`resourceEmpty` gates; no class-specific runtime logic, setting or compatibility version
is introduced. Summon Entity (`classResourceOnly`) declares `summoner-circle-1` to `-4`
(First–Third Circle max `@level`, Fourth Circle max 1) in the **Summoning circles** group with
`groupMax: "@level"`. The sheet header shows one widget with the four counts and their total; feature cards
do not track entities themselves. Counters start empty and have no automatic rest/scene/session reset.
Pay **Summon Entities** (an action with `summon: {count: "@tier"}`) to open a dialog listing each unlocked circle
as "<Entity> - <Circle>"; a circle unlocks when its feature, carrying `entity: {resource, name, steps?}`, is owned.
Limits: each circle's own maximum, the level-sized total, and the tier-sized amount per action. The Divine
Manifestation's `entity.steps` place its three Hallowed Hope dice on summon. Texts follow the playtest PDF.
In v2 (task J0) `entity` converts to an `entityPool {resource, name}` declaration (plus an `entities.summoned` rule for
`steps`) and `summon` to a `summonEntities {count}` step; see "Entities (J0)" in `AUTOMATION_V2_SCHEMA.md`. Since task K7
converted the class entry's `distributeHope` ("Host-linked actors (K7)"), the Summoner entries are v2 in the catalog.
Necromancy uses circle 1 for Fate Spirits, 2 for Shambling Corpses, 3 for Ghosts and 4 for the Death Knight.
Theurgy uses circle 2 for Angels, 3 for Archangels and 4 for the Divine Manifestation. The manifestation's
three extra Hope dice are a card-only pool shown on the Hallowed Hope card and count as one entity.

| Feature | Existing automation | Table-managed remainder |
|---|---|---|
| Aid of the Spirits | Pay 3 Hope; clear 1 Stress | `distributeHope: 2` dialog allocates 1-2 Hope among other PCs within Far range |
| Summon Entity | Pay 1 Stress; allocation dialog per unlocked circle with circle/total/tier limits; command Spellcast roll; header widget tracks four circles | Harmless tasks and range |
| Fate Spirit | Spend one First Circle entity; publish reroll instruction | Adversary's successful attack and reroll |
| Hunger of the Grave | Spellcast attack; result action spends one Second Circle corpse and reports total damage (5 x corpses before spending) and the removed corpse (`report.resource`/`per`) | Confirm hidden-Difficulty success; apply 5 physical damage per corpse counted before expenditure |
| Grim Harvest | Gain one Second Circle corpse without Stress, limited by the group's remaining capacity | Defeat within Far range |
| Ghostly Protectors | Third Circle-valued Evasion modifier, capped at +1 | None beyond maintaining the Third Circle count |
| Spectral Terror | Spellcast; successful-result action spends a Third Circle Ghost | Hidden-Difficulty success and target's 1 Stress |
| Deathly Warrior | Requires a Fourth Circle entity; successful noncritical Hope-attack action converts outcome to Fear, gives GM 1 Fear and prepares consumable 2d12 damage | Apply the prepared bonus only to the triggering attack; no automatic attack-to-damage binding |
| Knightly Bulwark | Severe-damage mitigation reduces marked HP by one and spends the Fourth Circle Knight | None beyond normal damage entry |
| Angelic Presence | Presence advantage option gated by a nonzero Second Circle | Select only when influencing others |
| Hopeful Strike / Divine Commander | Successful Hope/critical attack spend one Second Circle Angel to add a 1d10 (1d12 with a Third Circle entity) damage-roll bonus option, like Deathly Warrior | Hidden-Difficulty success and range; the bonus is magic damage, noted in its description |
| Heavenly Aid | Spend one Third Circle Archangel for flight report or free d6 Help roll | Positioning/recipient and using the Help die on the ally's roll |
| Divine Manifestation / Hallowed Hope | Summoning places three Extra Hope dice on the Hallowed Hope card; an optional host-resolved action/reaction roll option (`extraHopeDie`) spends one, rolls an extra Hope die, keeps the higher and sets the Fourth Circle to 0 when none remain | Nothing |

Hidden attack Difficulty follows the existing player-confirmed success convention. Success-result
actions reject a known failure, and Hopeful Strike's alternatives share an `exclusiveRollGroup`.
Deathly Warrior uses the existing outcome-conversion rules, which do not convert critical successes.
Restricting circles by subclass stage and keeping two Hope dice inside one Duality roll would require new runtime rules.
These omissions are deliberate, not silently approximated with unlimited ally claims or a d20 Hope die.

### Active-loadout conditional modifiers

`conditionalModifiers` contains passive modifiers with `loadoutDomain: {domain, min}`.
The domain comparison is case-insensitive and counts only cards in the active loadout, including the
source card when it matches; vaulted cards do not count. These modifiers affect sheet statistics, their
source breakdowns, roll bonuses and the host's Spellcast trait calculation. Older clients ignore the
separate `conditionalModifiers` field rather than applying the bonuses without the condition. This
currently covers the passive bonuses on Arcana-, Blade-, Bone-, Splendor- and Valor-Touched.
`conditionalActions` and `conditionalMitigation` use the same gate for Bone-Touched's attack avoidance
and Splendor-Touched's shared-use damage replacements. Older clients ignore these gated actions rather
than applying them without the loadout requirement. Grace-Touched substitutions are deliberately
player-managed, without payment action buttons.

`conditionalRollOptions` similarly gates optional roll choices by `loadoutDomain`. Codex-Touched's
`derivedProficiency` uses current Proficiency including bonuses; Sage-Touched's `traitValue` uses the
current total trait and its natural-environment bonus is player-selected. Sage's Agility and Instinct
choices share its rest limit, while its natural-environment option is unlimited. Dread-Touched's
optional roll bonus uses the GM's current Fear pool. Older clients ignore these options.

### Domain-card automation metadata patterns

This section records field interactions that are easy to misuse; it is a behavior reference, not a feature-completion ledger. The maintained catalogs remain the source of truth for individual entries.

- `unarmoredBase` specifies `{score, trait, thresholdsByTier}`. Bare Bones replaces the unarmored base,
  adds current Strength to its Armor Score, and adds level once to each threshold. Equipped armor and
  vaulting disable this base; stat breakdowns use the same calculation.
- `@total_<trait>`, `@total_spellcast` and `@total_proficiency` use current derived totals. Existing
  `@<trait>`, `@spellcast` and `@proficiency` expressions keep their base-value semantics.
  Resource `resetValue`/`minimumReset` define rest regeneration after expiring effects have been removed.
  Step `minimumAmount` clamps an award such as Flight's current-Agility tokens to at least one.
- Nested actions/reactions use `card:<book>/<spell>` keys. Both host catalog lookup and browser target
  selection resolve the exact nested spell; the host requires its book in the active loadout.
  `actionRoll.reaction` opens Reaction mode. Action rolls include a
  `featureAction:<source-key>:<action-id>` source tag for domain-card actions; selected domain-card options include
  `option:<source-key>:<option-id>` so a result action can require the specific cast or option.
- Trigger `successIfKnown` rejects a known failed roll, while hidden Difficulty remains player-confirmed.
  `criticalOnly` requires equal positive Duality dice on an eligible attack. `failedOnly` excludes
  critical successes. `exclusiveRollGroup` gives alternative reactions a shared per-roll exclusion;
  Blighting Strike cannot claim both failed-cast payments.
- Non-fixed damage reactions pass a pending action into the sheet damage dialog. Recheck the active
  source, reaction eligibility, use and aggregate costs before sending; pay and consume the use only
  after sending. Canceled/disconnected rolls spend nothing. This follows the client-side sheet damage
  pattern, not a host-acknowledged per-roll transaction across reloads.
- `resourceRoll: {resource, sides, bonusPerDie?, type?}` opens a Hope-spend or Stress-mark quantity
  dialog. A damage `type` labels the result as physical/magic; omitting it produces a utility roll
  (Arcane Reflection/Invigoration). `hopeDice` remains supported for Arcane Barrage.
- `splendorAction` selects host-authoritative Splendor workflows, gated by the additive
  `splendorAutomation` hello capability. Supported workflows include Healing Hands, Second Wind,
  Zone of Protection, Stunning Sunlight, Salvation Beam, Invigoration and Resurrection. Finished-roll
  actions validate the original session roll and reject duplicate claims. Healing Hands installs a
  long-rest debuff on its recipient; critical Spellcasts use successful healing. Life Ward selects an
  ally without an extra confirmation and automatically reports its protection.
  Second Wind sends `choiceId` (`hp`/`stress`) and an optional `targetActorId`; Hope/critical attack
  results allow a target choice defaulting to self. Sunlight sends `amount` Hope and reports both
  reaction-damage results. Salvation Beam sends `allocations: [{actorId, amount}]`, with total healing
  bounded by unmarked caster Stress and actual recipient wounds. Invigoration sends `restoreActorId`
  and `restoreKey`, restoring one spent use only after a six in its Hope-dice result.
  `/api/splendor/{actorId}` supplies sanitized eligible allies and exhausted feature cards for these
  pickers. Resurrection's result d6 handles permanent vault placement on 1-5. Zone of Protection's
  action report lets the caster and other players join, sharing its advancing die-value tokens and
  preselected damage mitigation until the die would exceed six. Restoration's tokens reset
  automatically on a long rest; it has no manual clear/prepare actions. Reassurance reacts on other
  players' action rolls (`otherPlayerOnly: true`); its `hostRollAction` prevents a second client-generated
  reroll. Healing Strike heals a chosen ally from a damage result. The host-owned
  `permanentlyVaulted` card flag prevents Resurrection recall through card/list controls, dragging or swaps.
- Roll options can use `resourceMultiplier` for an all-token numerical bonus or `allResourceDice`
  for an all-dice pool. Their clear-all steps run only on successful sending. `advantageDie: 8` changes
  the own advantage die, never disadvantage; `condition.markedHp` supplies Runic Adrenaline's minimum marked HP.
  Its `required: true` and `roll: "duality"` make the d8 automatic for both action and reaction rolls.
  The roll dialog has no advantage/disadvantage die selectors: it defaults to d6, applies the largest selected
  own-advantage override, and uses an active effect's `disadvantageDie` for disadvantage. Helper dice remain
  separate and fixed by the helper. Trigger-added reroll dice use the rolling character's applicable overrides.
  `magicDamage` changes weapon damage tags/type, `multiplier: 2` doubles the total, and `rerollBelow: 3`
  rerolls all eligible 1s/2s once through the existing host damage reroller.
- `damage.count: "spellcast"` uses the current total Spellcast trait instead of Proficiency.
  `vaultSource` is a host reaction operation that moves the active source card to the vault on validated
  success and increments the compendium revision; Counterspell uses it.
- Effect `exclusiveSource` replaces that caster/source's previous recipient effects on recast.
  Shield Aura's passive mitigation has `endEffectIfNoHp`: it expires only when its extra reduction
  caused HP to become zero, not when ordinary Armor or negation already prevented damage.
  `endOnMarkedHpCount` expires Vital Ward after actual HP marked by incoming damage reaches the
  specified threshold; non-damage HP changes and leaving the circle are explicitly manual.
  Vital Ward's recipient effects use activation-bound entry claims (below), so only the caster's
  damage ends the circle, not an ally's damage.

The host advertises optional `domainCardAutomationV3` alongside retained V1/V2 capabilities.
Current clients require V3 for host-dependent audited actions; older hosts disable those controls
without blocking connection. LAN compatibility version and settings contracts are unchanged.

### Bone/Valor feedback metadata

- Passive modifiers support `traitValue`, `divisor` and `round: "up" | "down"`; Untouchable uses
  half current Agility rounded up. Roll options with `traitChoices` render one dropdown defaulting
  to the highest current trait; `defaultOn` preselects it. `weapon: "any"` requires a weapon roll
  and excludes spell-damage contexts. `requiresRollOutcome: "hopeOrCritical"` restricts Forceful Push
  to damage opened from an eligible attack result.
- Result triggers support `containsDie` (Redirect), `weaponDamage` (Breaking Blow), and
  `deathrunResult` (End Run, see Deathrun below). Existing `criticalOnly`, `audience: "ally"`, `rerollDualityDie`,
  `successIfKnown`, `chatBenefits` and `removeFear` place payments on the relevant results.
  Unknown attack success, proximity and narrative consequences remain table-confirmed.
- `hostOwned` actions/options and `hostRollAction` casts use the existing feature endpoint for
  transactional payment, dice, effects and chat. Breaking Blow's host-owned damage option consumes
  its prepared effect only when selected and committed.
- Deathrun (multi-target dice) is v2 since task H1. In the v1 form, an effect with `deathrun: true` and a `counter`
  holds exactly one damage roll option with `deathrun: true` and `weapon: "any"`, and a `deathrunResult` trigger of the
  same source names the effect in `endEffect`. The converter turns them into v2 rules of the effect: the run's first
  weapon damage roll adds one Proficiency die (`outgoingDamage {proficiency: 1, minimumProficiency: 0}`, so a
  Proficiency below 1 is not raised to 1 first) and carries the option's tag on its weapon dice; on a roll with the tag,
  **Continue Deathrun** posts the roll again without one chosen weapon die (`repostRoll`: no new dice, the other
  contributions are reused), **End Deathrun** ends the run, and the run ends by itself when a roll keeps one weapon
  die. A die a feature maximized (Versatile Fighter) stays a removable die of the run, as in v1. The effect counter counts
  the damage rolls. `deathrunRoll` and `deathrunRemaining` are written by v1's host on a stored effect and are rejected
  in a definition. A source still in the v1 form (a homebrew catalog, a stored copy, an effect started before the update)
  keeps v1's Deathrun: the host stores the first roll on the effect and each later damage window removes a chosen die
  from it. Another feature reuses the behavior with its own v2 rules (a
  `repostRoll` step with its own `count`, `label` and dice filter); see "Multi-target dice (H1)" in the
  [schema reference](AUTOMATION_V2_SCHEMA.md).
- Rest modifiers with `repairAllies` clear that many marked Armor Slots on eligible allies and
  name the recipients in chat. A rest passive with `chooseAlly` selects a recipient;
  Recovery pays Hope and grants an effect with `rest.longMovesInShort` and `consumeLongRestMove`.
  This allows exactly one long-rest move and expires at the recipient's rest.
- Mitigation `giveFear` grants GM Fear on application; `clearStress` clears Stress only on committed
  HP damage. `hiddenRoll` conceals dice in the dialog and rolls authoritatively on application,
  publishing faces only in the final damage report.
- The optional `boneValorAutomation` hello capability advertises these feature-endpoint transactions.
  Existing messages/endpoints and saved sheets remain readable by older clients; settings, Online Play
  protocol and LAN compatibility versions are unchanged.

### Sage and Arcana amounts, tokens and grants

- Actions/triggers may declare `selectAmount: {resource,label,min?,store?,base?,addToRoll?}`.
  The browser asks for a whole number (minimum 1 unless overridden); the host validates current
  availability and pays the selected amount atomically. `store` replaces that token pool with the
  selected amount plus `base`. `addToRoll` adds the selected number to the persisted result.
  Confusing Aura permits zero additional Stress and always retains its initial layer.
- `castTokens: {resource,sides}` selects a cast payment and persists `spentTokens: {key,amount}`
  on its roll. Its `spentTokenDamage: {sides}` result action uses that saved amount, never the
  current pool. `resourceRoll: {resource,sides,bonusPerDie?,type?}` instead chooses a current
  resource payment on the result and rolls the scaled damage, as used by Falling Sky.
- `spellcastSuccessSteps` runs automatically at `spellcastDifficulty` (including critical success).
  Step `minimumAmount` clamps expressions such as `@total_agility` to Flight's minimum one token.
  `hideSpellcast` suppresses prose-derived generic casting controls. Resources with `sessionReset`
  refill from that expression at New Session; ordinary session pools still clear.
- Token-bound buffs use existing `tokenResource` and preselected `hostOwned` roll options.
  Effect `surgeResource` ends an overflowing Wild Surge above 6, resets its pool and marks Stress.
  `maintainOnAction` names the exact selected effect option needed to retain Force of Nature;
  `endOnAttack` removes Cloaked. Fane's critical trigger adds `spellDomain: "Sage"`.
- `layerRoll: "<resource>"` rolls a d6 per current layer: any 5+ prevents the attack and removes
  one layer; otherwise all layers end. The result and remaining pool are reported in chat.
  Conjured Steeds uses `benefitsPerAmount` and
  `excludeSourceActor`: persisted invitations have `maxClaims` equal to selected Hope minus
  the caster's mount and cannot grant another mount to the caster.
- `witchGrant`/`witchLinked` also accept `runeWard` and `sprites`. Rune Ward uses the transferable
  talisman inventory marker and a one-token mirrored pool; mitigation `destroyResourceOnMax`
  depletes it on the maximum die face, while `reportRoll` emits its separate chat report.
  Sprites mirror the caster's pool on all characters for attack and extra-Armor payments.
- Downtime table `forage: true` defers rolling/rewards to the host. A 6 creates source-only,
  exclusive rest-chat choices whose `inventory` step supplies an `itemId` from the five approved
  `foraged-*` consumables. The host enforces the party carry limit and copies catalog automation.
  Luck Charm's `rerollAnyDie: true` widens its result trigger to any roll and exactly one die,
  without widening ordinary damage reroll restrictions.

### Grace/Codex feedback metadata

- `target: "anyActor"` opens a single-target picker including offline actors; it does not apply an
  effect to everybody. `allActors` retains its existing group-target meaning.
- Effect `rest` can grant `extraMoves`; Safe Haven's caster action grants the effect and publishes an
  entry claim for allies. A rest passive's `castBeforeRest` names the host action to perform before
  resolving downtime; `excludesEffect` hides this cast choice when already sheltered.
- `chatBenefits[].transferStress` is a host-validated, exclusive paired-sheet transaction. The claimant
  chooses up to their marked Stress and the caster's free Stress slots; the caster gains Hope capped
  by their Hope track. Claims publish a separate report naming the benefit and actual changes.
- Mitigation `gainTokens: {resource, perHp?, amount?}` adds to the pool only after confirmed damage;
  Never Upstaged uses the actual HP marked. Its printed whole-pool damage bonus is preselected in the
  damage roll and hidden at zero; it does not modify the attack's hit roll.
- `giveFear` grants GM Fear atomically with the action's use and report. `chatDamage` exposes an
  independent damage button on that report; the corresponding card damage action remains usable.
- `rerollDualityDie: "hope" | "fear"` changes one die, its breakdown, total and outcome on the original
  trait roll. Endless Charisma's alternatives share `exclusiveRollGroup: "charisma-reroll"` so either
  choice blocks both buttons for that roll; `excludeRolls` rejects attacks and reactions on both the
  browser and host. Existing class `reroll` workflows are unchanged.
- Grimoire objects must contain only one `automation` key. Duplicate keys shadow earlier definitions
  and are rejected by regression checks rather than silently hiding configured actions.
- `copycat: true` opens the unique, level-sorted active-card picker. Copycat spends its long-rest use
  and half-level Hope cost rounded up only on host-confirmed selection. `borrowedCard` stores the
  canonical copied card and source actor; its actions, nested spells, effects, resources, roll options,
  mitigation and rest benefits use isolated `card:Copycat/<name>` keys. The borrowed card does not
  occupy another loadout slot or count toward domain loadout requirements. Any rest or source vaulting
  removes it and its linked effects; sheet saves cannot fabricate or edit its automation.
- Invisibility's recipient effect uses `linkedTokenResource`, `sourceActorId` and `sourceKey`.
  Its preselected action option spends the caster's token pool only when the host commits the roll;
  resending the same roll cannot spend twice. Zero tokens or source removal ends the linked buff.

### Blood metadata

- Actions/triggers with `bloodAutomation: true` require the additive host capability of the same name.
  Older hosts remain connectable; no DM Link compatibility version or settings change is required.
- `witchAction: "lifeblood"` pays the configured HP cost and creates a host-owned source activation.
  The existing `witchTalisman` inventory marker links one transferable Lifeblood Talisman and its
  holder-only mitigation to that activation. It expires on recast or zero caster marked HP, not rest
  alone. Its `when.minMarkedHp: 2` mitigation checks actual HP before replacement, after remaining
  HP and Armor, and spends 1 Hope for a single HP reduction, with no token pool.
- `deferSourceUse` checks the source use limit without consuming it on the card's action roll.
  Mutual Suffering consumes the rest use only through its successful-result trigger.
- `hostRollAction` on an action with `actionRoll` and `chatBenefits` pays the configured cost and
  source use on the host when the tagged roll commits; the browser must not pay them again.
  Bloodbath uses this to publish benefits on the Spellcast result itself. Claims accept both roll
  and chat references and persist the claim and recipient changes atomically.
- `chatBenefits[].cost` is paid by the claimant before applying the benefit; no free Stress slot
  rejects Bloodbath's healing without spending or claiming. `sourceOnly` restricts a benefit to the
  exact original caster actor, including among multiple actors owned by one player. Sanguine Feast's
  fixed 1/2/3-HP refunds use this with once-per-message claims; the defeat condition is table-confirmed.
- Effect `requiresSourceEffect` names a caster effect. The host stamps its exact `activationId` into
  chat benefit definitions, rejects stale invitations, and removes recipient effects when that
  activation ends or is replaced. Vital Ward uses this for physical/magic circle entry. Removing a
  recipient buff when leaving does not recreate it automatically.
- Glyph of Hemorrhaging grants a caster buff with `endOnDamage: 3` and an effect-local Stress action.
  Vitality Manipulation uses `when: "fear"` / `"hopeOrCritical"`, `successIfKnown`, and one
  `exclusiveRollGroup` for its calm/anxious result actions. Target Stress changes remain narrative reports.

### Witch metadata

Commune's `sendRoll.dice: "@spellcastd6"` resolves the current total Spellcast trait as the dice count;
the long-rest use is spent only after the roll is sent. Its description includes the sensory-result chart.
Walk Between Worlds and Night's Glamour use `actionRoll {trait: "spellcast", difficulty: 13}` with
feature-source-specific `when: "success"` triggers. The Walk roll has `usesSource: false`; only its
chat action entering beyond the veil spends Stress and the rest use. Glamour's free `automatic: true`
trigger is applied by the host on success without an additional button.

Token resources declare `whileEffect` with their source effect's name and `resetOn: "rest"`.
Witch resources and Lunar `effectCounters` declare `cardOnly: true`: counters appear only on their
own feature cards, not as class resources in the header. Linked talisman mirrors are also excluded
from the header; their values remain available internally for damage mitigation.
An effect's `tokenResource` removes it when its pool reaches zero. Together these clear Walk tokens on
End scene and Circle/Talisman tokens on expiry; token-spend actions use `usesSource: false`.
Circle and Moonbeam source effects declare `witchGrant: "circle"|"moonbeam"`; the host distributes
source-linked benefits to campaign characters, including offline owners. Circle bonuses are passive
thresholds/Evasion and a preselected attack option; Moonbeam preselects +1 Spellcast until scene end.
Recipients may dismiss out-of-range grants without having them reapplied during that activation.

`witchAction: "talisman"` asks for Hope and uses the authoritative feature endpoint to create a
transferable, creator-linked loot item. Its holder's mitigation spends the original witch's tokens,
not an independent copy. Transfer, token spending and expiry reconcile inventories and effects on the
host. Depletion or the creator's rest removes the item from its current holder.
Inventory stores `witchTalisman {sourceActorId, activationId}`; linked buffs carry `witchLinked`,
`sourceActorId` and `activationId`. Each held talisman has an independent host-mirrored
`talisman-tokens:<sourceActorId>:<activationId>` resource, so spending one cannot debit another creator.
Source marker metadata `witchRecipients` retains manual party-grant dismissals for that activation;
`witchTalismanCreated` prevents recreating a moved item. These host-maintained fields are not catalog rules.

Glamour uses `endOnMarkedHp` and `endOnDealtDamage`. A mitigation/roll option's `preserveEffect` pays
Stress to keep the named buff. No incoming HP means no maintenance cost. `roll: "trait"` matches
trait-bearing action/reaction rolls; appearance-based advantage stays optional and player-confirmed.
The runtime effect's `hpMaintenance` counter records paid incoming-damage maintenance independently
of simultaneous Stress recovery; an unchanged receipt cannot preserve it through a later hit.

Lunar Phases declares `lunarPhases[] {faces, effect}` plus `witchAction: "lunarRoll"|"lunarAdvance"`.
Its session roll and rest-limited Hope-cost increase have independent action limits. The active effect's
`counter` stores the d6 face, displayed by `effectCounters`; increasing 6 wraps to 1 and replaces the buff.
Face 1 supplies Hope-cost Minor-damage negation, 2-3 passive +2 damage, 4 passive +3 thresholds, and
5-6 passive +1 Evasion. Only New session refreshes the session roll; rests preserve the face.

The additive `hello.witchAutomation` capability gates the linked workflows and success actions on
older hosts. No settings or DM Link compatibility version changes are needed.

### Warrior metadata

Combat Training declares `ignoreWeaponBurden: true`, applied by creation and equipment while retaining
one primary and one secondary slot. Rise to the Challenge uses `condition: {unmarkedHp: {min: 0, max: 2}}`
with `hopeDie: 20` and `defaultOn: true`. Courage uses a Fear `rollTrigger` with `failedOnly: true` and
`excludeRolls: ["reaction"]`; an unknown Difficulty leaves failure player-confirmed.

Slayer declares `classResourceOnly: true` and no actions, plus
`hopeReward: {resource: "slayer-dice", amount: 1, roll: "action"}`. Its `session: true, sessionHope: true`
resource converts unspent dice into capped Hope before New session clears the pool. Scene endings,
reconnects and hosting restarts do not convert dice. Attack/damage options declare
`quantity: {resource: "slayer-dice", label: "Slayer Dice to spend"}` and `diceResource: "slayer-dice"`.
The roll breakdown retains a `Dice resource` note identifying these dice independently of source labels.
Weapon Specialist's `secondaryWeaponDie: true` damage option adds exactly one equipped secondary weapon
die (not its flat bonus), costs 1 Hope and uses `usesSource: false`. Its independent source-wide
`uses: {max: 1, per: "longRest"}` limits `rerollResourceDice: "slayer-dice"` on finished attacks/damage
to rerolling only those dice showing 1. The original roll, total, breakdown and history update atomically
with the spent use; duplicate requests and rolls without eligible dice are rejected.
Slayer reward/reroll chat actions require the additive `hello.warriorAutomation` capability.

Martial Preparation declares `partyDowntime: true`: the host maintains a `partyDowntimeGrant` effect
with the granting feature's downtime actions on every other campaign sheet, including offline actors.
It does not add slots or a resource counter. Its gain step's `fallbackEffect` is applied only if the target
does not define that resource; otherwise the normal pool gain is used. The fallback's attack/damage
options share `endEffect`, consuming the one d6 buff. Grants are reconciled on sheet reads and changes;
removing the granting feature removes access, not previously earned dice. This is additive Online Play
behavior, not a settings or DM Link compatibility change.

### Ranger companion metadata

Beastbound's foundation feature declares `automation.companion`: starting `evasion`, `stress`, `maxStress`,
`damage`, `range`, ordered `dice`/`ranges`, and `options[] {id, name, text, max, choose?, stat?, value?, automation?}`.
The official companion sheet allows three selections each of Intelligent, Vicious, Resilient and Aware;
other options have one. `choose: "experience"` increases a selected Experience; `choose: "attack"` raises
the die or range by one step. `stat: "hope"` marks Light in the Dark's additional owner Hope slot;
`stress` and `evasion` increase companion stats. Names/prose are not used to discover the companion subclass.

Expert Training and Advanced Training declare `companionTraining: 1` and `2`: additional choices **when
acquired**, not on every subsequent level. Creation stores optional `mancer.choices.companion`; the owner
sheet stores optional `companion` state and level records store `companionTraining`/`companionExperience`.
Deferred setup catches up training and tier-milestone Experiences since subclass acquisition.
Multiclass acquisition itself counts as a companion level-up; there is no retrospective pre-acquisition training.

Creature Comfort uses shared once-per-rest actions with `companion: "comfortHope"|"comfortStress"`.
Loyal Friend's sheet action uses `requiresCompanion` and the standard action announcement, without a confirmation, to spend
its long-rest use without changing damage tracks. Battle-Bonded has no activation; players check its
conditional Evasion passively. Hold Them Off retains its normal action and also uses a damage `rollOptions` entry costing 3 Hope.
Loyal Friend's `companionIntercept` mitigation uses `when.lastHp`, `replaceHp`, `insteadOfArmor` and the
same source-wide long-rest use for the other direction. These are local sheet/damage actions, like existing
damage mitigation. `companionArmored` requires learned Armored and uses an `armor: 1` cost instead of companion
Stress; it is mutually exclusive with the regular companion interception. Positional prerequisites
are confirmed explicitly. `requiresCompanion` gates an action
or effect on companion availability; `confirm` supplies a table-prerequisite prompt.

Command rolls include the additive `companion` source target, use companion Experiences instead of owner
Experiences, and otherwise reuse existing Spellcast/attack/damage infrastructure. The `on: "companion"`
Hope trigger offers the conditional next-action advantage through existing chat feature reactions.
Weapon-range and critical melee benefits recognize a companion attack on the owner's saved sheet.
Chat sharing reconstructs the companion weapon from that same saved state for identity validation;
the generated attack is not transferable inventory.
No new required messages, settings or compatibility-version changes.

In v2 (task J2) the Beastbound entries ship as v2: `companion` becomes a `companion` declaration (the same fields, in an
unconditional passive rule; each option's `automation` is a v2 block run while the option is trained), and the behaviour v1
attached to three option IDs is declared on the option instead: `stat: "hope", value: N` (N extra owner Hope slots, Light in the
Dark), `armored: true` (an owner Armor Slot may replace companion Stress) and `rescue: true` (Bonded's last-HP rescue).
`companionTraining: N` becomes a `companionTraining {count}` declaration; `requiresCompanion` a `require` of `companionAvailable()`
(an effect's `while`); `comfortHope`/`comfortStress` a Hope gain and clears of `stress` and the `companionStress` track; `on:
"companion"` the roll target `source:companion` with a `companionAvailable()` condition; Loyal Friend's intercepts `require` steps
(`companionAvailable()`, `companionTraining("armored") > 0`) plus a `companionIntercept {armored?}` declaration. A differently named
companion only needs its own `companion` declaration. See "Companion lifecycle (J2)" in `AUTOMATION_V2_SCHEMA.md`.

Rules reference: [official SRD](https://www.daggerheart.com/srd/), Ranger/companion sections, and
[official character sheets](https://www.daggerheart.com/downloads/), Ranger Companion sheet.

### Brawler and martial stance metadata

`classes.json` maintains Brawler mechanics without inferring rules from feature prose:

- `unarmedWeapon` is a weapon template without a trait. When no real primary or secondary is equipped,
  the sheet synthesizes it with `generated: "brawler"`, remembers `brawlerTrait`, and shows its Evasion buff.
  Generated weapons are never added to carried equipment.
- `criticalMelee: {hope, stress, proficiency}` adds to the standard critical rewards and attack-linked
  damage Proficiency only for Melee weapon attacks. Rewards remain a single host-authoritative claim.
- Roll options support `weaponRange`, `requiresFeature`, `excludesFeature`, `exclusive` (mutually exclusive
  cost group), `combo: true`, and `proficiency` (attack-only bonus carried to that attack's Damage button).
  `quantity.resource: "hope"` uses the current Hope track, initially selects a quantity of 1, and scales costs.
  Selecting Combo Strike does not add ordinary dice: the optional `damageRules.comboDie` request asks
  the host to roll an unmodified nondecreasing chain, including the final lower face, after normal damage.
  This extra damage is not maximized for a critical; whole-damage doubling includes it without changing
  the Combo Die faces. Its selection placeholder becomes one actual-damage row. Excessive chains explicitly fail
  at the host's dice limit instead of returning a partial result.
- Roll contributions optionally carry a description-only `rollSource: {name, text, source}` snapshot.
  The host validates the same bounds as the main roll source (240 characters for name/source, 16,000 for text)
  and persists it on the breakdown detail. Browser and desktop rows preview these sources on hover/focus.
  Snapshots contain no automation and do not authorize mechanics. Combo Strike and whole-roll multipliers
  retain the selected feature's snapshot when replacing placeholders; weapon dice and fixed bonuses remain
  separate, and Proficiency remains an explanation of the weapon pool. Additive extra-die effects are
  separately attributed; keep/discard transformations remain pool explanations.
- `stances: [{name, tier, chooseTrait?, effect}]` declares the known-stance choices. Creation persists
  `stances` in its choices and `knownStances` on the sheet; level history records newly learned `stances`.
  Two distinct tier-1 choices are required at foundation (including multiclass acquisition), then one
  unknown stance from the current tier or below per level. `shiftStance` actions pay their configured cost
  after a known-stance picker; `refocus` actions replace Focus with the highest of Instinct d6s, once per
  rest using their own `uses`. At Instinct 0 or lower, clear Focus to 0 without rolling.
  Martial Artist's separate `Focus` foundation feature owns the resource and Refocus action.
  Stance Fighter declares `grantsFeatures: ["Focus"]` to upgrade existing sheets without resetting
  Focus or its spent Refocus use. It retains shifting, stance definitions and their exact rules text.
  Only a selected stance with `chooseTrait: true` shows a trait picker (Favored).
- A stance effect has `stance: true`, `until: "scene"` and descriptive `text`. Exactly one is active;
  Severe final damage and marking the last HP drop it. End-of-scene removal uses the Effects tab.
  `chooseTrait` adds a `roll: "damage"` modifier with `traitValue` set to the selected trait, including
  its current passive bonuses. Effects can supply `rollOptions`, `actions`,
  `mitigation` and `damage: {extraDice, dropLowest, maximumOnes?}`. Extra/kept dice apply independently
  to each base weapon pool (including both Brawler's Strike pools). `maximumOnes` becomes the optional
  `damageRules.maximumOnes` request, resolved before keeping dice on the host, never on Combo Dice.
  `hello.brawlerRolls` gates these optional damage rules; older clients retain ordinary rolls.
  A stance effect's `damageTypeChoice: true` shows the physical/magic selector in every weapon damage dialog while the
  stance is active (Otherworldly). Loading a sheet refreshes its active stance descriptions and that flag without
  replacing chosen-trait modifiers.
  Generated weapon roll sources include the granting feature's rules when the weapon has no feature text.
- Stance Fighter's `rollTriggers` use `requiresEffect` and optional `weaponRange`. Invigorating uses
  `check: {dice: "1d4", success: 4, gain: "focus"}` for a capped, once-per-attack host check; successful-hit
  and positional prerequisites stay player-confirmed. Non-fixed trigger `damage` opens the normal
  Proficiency damage dialog (Focus Cannon), without paying the originating roll's cost again.
- Mitigation can use `reflectHp` (report the actual HP for Eye for an Eye), `finalSevere` plus
  `recoveryChoice` (automatic Hope-or-Stress recovery after applying damage), and `insteadOfArmor`
  (Stable's Focus-funded severity reduction, mutually exclusive with marking Armor).
  Target HP/Stress and forced movement stay table-managed because attack chat has no target actor.

No settings, required protocol fields or LAN compatibility versions change.

### Weapon feature metadata

Weapon-owned roll `modifiers` apply only to rolls made with that weapon (including its alternate profiles), never to
spell, feature or other-weapon rolls. A modifier's `weapon: "primary"|"secondary"` instead applies it to rolls with
the equipped weapon in that slot (Trusty). Weapon-owned roll options default to the source weapon (see `rollOptions`).
Weapon-owned `rollTriggers` appear only on their own weapon's results; `primaryWeapon: true` targets the equipped
primary weapon (Entangling) and `anyWeapon: true` any weapon attack (Vorpal Shard's Targeted, Void Needle's Inverted).
Browser and host both enforce this scoping. Features worded "a weapon attack" use `anyWeapon`; plain "an attack" means
the weapon's own attack.

- `alternateProfiles: [{label, trait, range, damage, damageType?}]` adds a second attack row with its own Attack and
  Damage buttons (Versatile, Stockpiled). Rolls keep the weapon name and add a `weaponProfile:<label>` source tag;
  chat Damage buttons, range-gated triggers and the host's range checks use the profile's statistics.
- `damageTypeChoice: true` shows the physical/magic selector in that weapon's damage dialog.
- `requirement: {trait, min?, max?}` blocks attacks while the current trait total is outside the bounds (Pompous).
- `reloading: {dice, fail}`: after every attack with the weapon that is not tagged `reroll`, the Online Play host rolls
  the die and reports it on the attack card. On `fail` it adds a manual `"<Weapon>: Unloaded"` debuff
  (`unloadedWeapon`) whose Reload action marks 1 Stress and ends it; the weapon's Attack button and the host reject
  attacks with it until then. Chat rerolls (`reroll: "duality"`) add a `reroll` source tag and never roll Reloading.
- `damage.onesAs: N` counts damage dice showing 1 as N; `damage.explode: "once"|"repeat"` rolls one extra die of
  the same size per maximum face, and with `repeat` extra dice can trigger again (bounded by the host dice limit).
  `damage.label` names the rule in the breakdown. Both are host-rolled `damageRules.weaponRules`, apply to all positive
  damage dice of the roll and require `hello.weaponAutomation`; older hosts block only these rolls.
  `damage.onesBonus: N` (2-100) adds one dN to the result per kept positive damage die showing 1 (Rampage d10);
  the extra dice appear as `<label>: extra dice` in the breakdown. A Beastform feature's `automation.damage` is
  copied onto the form effect, so it applies to the form attack while transformed.
- Roll options: `required: true` is preselected and cannot be unticked while payable (Painful); `damageDie: 20` on an
  attack adds a `damageDie:20` tag so that attack's Damage button rolls d20 weapon dice (Devastating); `weaponName`
  restricts an option to the equipped weapon of that name. Costs may use `gold` (coins; one handful is 10).
- Triggers: `disadvantage: true` rerolls with an added -d6 (Rebounding). A `check: {dice, success}` without `gain`
  applies the trigger's `steps` on the success face, and a selected `choices` entry may supply its own `steps`
  (Invigorating, Lifestealing). These host workflows require `hello.weaponAutomation`.
- Mitigation `storeHalvedDamage: <EffectDef>` stores the damage removed by halving in that effect's `stored` damage
  option value, accumulating across uses (Channeling's rest-duration "Claws of Yifang: Channeling").
- `sendRoll.dice` supports `@total_proficiency`, `@armor_available` (unmarked Armor Slots before the action's cost)
  and `@armor_score` (Parry, Deflecting).

| Weapon feature | Automation |
|---|---|
| Reliable, Heavy, Cumbersome, Protective, Barrier, Brave, Padded, Destructive/Incendiary penalties, Massive, Powerful, Sharpwing, Bonded | Passive modifiers or kept-dice damage on the weapon's own rolls. |
| Paired, Double Duty, Focused, Trusty | Primary-weapon damage options / attack modifier. |
| Quick, Ricochet, Bouncing (Stress quantity), Volleyed, Aimed, Dueling, Omnipresent, Extending, Charged, Accelerator, Devastating, Persuasive, Life-Linked | Attack, trait or Spellcast roll options with their costs. |
| Follow-Up, Greedy (10 gold), Painful (required) | Damage roll options. |
| Concussive, Grappling, Restraining, Entangling, Deforming, Magnetic, Draining, Catalytic, Lucky, Rebounding, Targeted, Locked On, Inverted, Invigorating, Lifestealing, Bolstering | Buttons on the attack result; target consequences stay with the GM. |
| Versatile, Stockpiled, Otherworldly, Pompous, Reloading, Brutal, Recursive, Serrated, Self-Correcting | Profile rows, type selector, attack requirement and host dice rules above. |
| Parry, Deflecting, Startling, Swatter, Ethereal, Watchful, Make Them Dance, Webslinger, Healing | Sheet actions, rest passives and roll/report actions. |
| Braced, Channeling | Incoming-damage options. |
| Scary, Deadly, Burning, Eruptive, Freezing, Hooked, Tethered, Doubled Up, Venomous, Disturbing, Nonlethal, Poisonous, Piercing, Echo, Long, Sheltering, Returning, Retractable, Hot, Timebending, Incorporeal | Manual: they change only targets, nearby creatures, allies or the narrative. |

Catalog weapons are refreshed on catalog-linked sheets by the host's catalog merge; customized or unlinked carried
weapons keep their saved automation until re-added from the compendium.

### Item and consumable metadata

Every item and consumable entry was audited individually. Consumable sheet actions use up one unit after they
succeed (after a roll/damage dialog is sent or a host action commits), with these additive controls:

- `keepItem: true` never uses up a unit (Aetherflower). `portions: "<resource>"` spends from an item-declared
  portion pool and uses up the unit only when the pool is empty; consuming a unit (by any action) refills the item's
  portion pools to `initial` for the next unit (Boomberry Jam 5, Pastries of Warmth 4).
- `table: {dice, outcomes: [{min, max?, text, steps?}]}` rolls once after costs; the first inclusive range
  containing the total is reported and its steps run (Ancient Runestone, Box of Many Goods, Sun Tree Sap, Boomberry,
  Eclipse Coin and Two-Faced Aegis Brooch with `1d2` coin flips).
- `selectAmount` actions replace `@amount` in their cost, steps and damage dice with the chosen amount (Armor
  Stitcher). `minimumHope` blocks an action below that Hope; `cost: {hope: "@hope"}` spends all Hope (Backsies Stone).
  `@<resource id>` values (and damage dice counts such as `@jam_portionsd8+4`) read custom pools.
- `refreshUses: "long"|"short"` clears rest-limited usage counters as if that rest had been taken (Cockerel Claw Tea).
- Steps may target `scars` (gain/clear) and `permanentHp` (`mark` permanently loses that many HP slots); `mark` accepts
  `amount: "all"`. `doomsday: {effect}` runs the Doomsday Potion sequence: a d12 per Hope slot (2d12 keep highest when
  marked), a scar for every result below 12 and, on the first 12, clearing all HP/Stress and adding `effect`.
- Report amounts are evaluated before the action's steps, so an action may report and then clear a pool (Lightning Scarab).
- Modifiers accept `min`/`max` clamps (Berserker's Brew: `@total_instinct`, at least 1).
- Roll options: `dieSizes: [4, 6, ...]` shows a die-size dropdown (first is the default) and rolls one die of the
  chosen size (Hero's Powder). `requiresResource` offers the option only while that pool is above 0 without spending it;
  `expendOn: <face>` lets the Online Play host empty that pool and report it on the roll card when the option's own die
  shows that face (Superior Alconite Crystal). Item options add `option:item:<name>:<id>` roll-source tags. Older hosts
  never expend the charge.
- Mitigation `storeDamage: "<resource>"` adds the incoming damage to that pool on apply (Lightning Scarab).
- Rest passives accept `minHope` (Hopekeeper Locket imbues only from 6 Hope; otherwise the report notes the skip).
- `resourceRoll.resource: "gold"` asks for handfuls of gold (10 coins each) and rolls one die per handful (Gambler's Fallacy).
- `sendRoll.dice` accepts trait counts such as `@Agilityd6kh1` (current trait total, never negative; zero dice roll 0)
  with `base: "evasion"` (Vial of Darksmoke).
- Thrown consumables make an attack roll whose action grants a pending-damage effect carrying the `damage` action;
  the attack card's Damage button and the Effects tab both roll it and end the effect (Arcane Shards, Dragonbloom Tea,
  Abyssal Sap). Reusable gear with `actionRoll.attack` and a `damage` action (Ice Gloves) works from the chat too.
- `automation.attach: {to: "weapon"|"armor", requires?: {noFeature?, range?, nameIncludes?, damageType?}, feature?,
  automation?, trait?}` adds an **Attach to…** button. It moves one unit onto an eligible equipped or carried weapon/armor
  (generated weapons excluded), stores the gear's pre-attachment `attachmentBase` and lists `attachments` on the gear.
  Attached feature, automation (arrays appended, other fields only when absent) and attack trait apply while attached;
  **Detach** recomputes or restores the baseline and returns the unit to the inventory. One attack-trait attachment per
  weapon. Catalog refreshes keep attached values as overrides. Covers Bloodstone, Greatstone, the six Gems, Tarrasque
  Sinew, Tortoise Horn, Airblade Charm, Valorstone and War God's Sigil.

Ally benefits use chat claims (Bottled Song, Ciscan Fog Bottle, Hopehold Flare, Arcane Prism, Hero's Helm critical
attacks). Recipe downtime moves declare `downtime.craft: "<consumable id>"`; such rests go through the Online Play host
(like Forager), which adds the complete catalog consumable to the inventory, stacks it with identical copies and rejects
the rest if 5 of that consumable are already carried. Remaining manual boundaries: adversary
conditions/targets and areas, timers measured in minutes or hours, permanent Hope-slot gains (Prismatic Water), choosing
which Experience a free use applies to (Mnemonic Potion), and range/narrative prerequisites.

### General automation fields

Actions, roll options, roll triggers, mitigation options and feature `automation` blocks accept an optional `texts` object
(`button`, `blocked`, `chatButton`, `roll`, `reportTitle`, `report`, `name`, `option`, `optionNote`, `applied`) with `{placeholder}`
templates that change displayed wording only; costs are always appended by the app. See the README section
"Configurable automation texts" for the field and placeholder tables. Unknown fields or placeholders are logged as
host warnings; they never block loading.

```json
{
  "modifiers": [ { "stat": "evasion", "value": -2 }, { "roll": "trait:Finesse", "value": 1, "consume": true } ],
  "resources": [ { "id": "favor", "label": "Favor", "initial": 3 } ],
  "creation": { "hp": 1, "domainCards": 1 },
  "rollOptions": [ { "id": "patron-die", "label": "Patron Die", "roll": "action",
                     "dice": "1d6", "diceByLevel": { "5": "1d8" }, "cost": { "favor": 1 },
                     "description": "Only actions related to your patron's sphere of influence." } ],
  "uses": { "max": 1, "per": "longRest" },
  "actions": [ { "id": "drink", "label": "Drink", "cost": { "hope": 1 },
                 "steps": [ { "op": "clear", "resource": "hp", "amount": "1d4" } ] } ],
  "manual": [ "Resolve targeting and situational prerequisites using the source description." ]
}
```

The example illustrates independent fields, not one exported game feature. Do not copy its shared `uses` onto a
feature with independently limited sub-abilities: a source-wide limit applies to **all** its actions/options.

- **Passive modifiers** (`stat`): `evasion`, `armorScore`, `majorThreshold`, `severeThreshold`, `thresholds`,
  `proficiency`, `loadoutMax`, `traits`, `trait.<Name>`. Values are numbers or `@tier`, `@level`, `@proficiency`,
  `@spellcast`, `@<Trait>` (optionally prefixed with `-`). They apply while the source is active (equipped armor and
  weapons, learned features, loadout cards, or an active effect).
- **Roll modifiers** (`roll`): `action`, `attack`, `damage`, `spellcast`, `trait:<Name>`; `value` is a flat bonus,
  `dice` extra dice. `action` matches trait, attack and Spellcast rolls, **not damage**.
  `consume: true` removes the modifier after the next matching roll; an effect without modifiers left
  is removed. Prepared consume modifiers (a drunk potion) are offered in the matching roll dialog as pre-ticked
  options instead of being applied silently; unticking keeps them for a later roll.
- **resources**: optional array of `{id, label, initial, max?, session?}` for numeric custom pools. `initial` and `max`
  are numbers or supported formula strings. Omit `max` for an uncapped pool; never infer a cap from Hope or a
  description. Resource ids are stable, shared sheet keys, so a Warlock subclass can spend the `favor` declared
  by its class's Favor feature. Initial values are applied once, not every render/re-equip. Resource counters
  are not rolled-die collections: use `dicePool` for distinct rolled values.
  Rally Dice use consumable effects instead of numeric resource pools.
  `session: true` declares a session pool (initially 0): it is saved with the sheet like other pools and
  reset to 0 when the DM clicks **New session**.
  Know the Tide uses this with `max: "@level"`; its Fear-roll trigger gains tokens once per roll.
  `longRestLoss` subtracts that many tokens automatically on each long rest, floored at zero (Feed).
  `resetOn: "longRest"|"shortRest"|"rest"` restores the pool to `initial` on that rest;
  a long rest also counts as a short rest. Toxic Concoctions uses `initial: 0, resetOn: "longRest"`.
  `group: "<label>"` with `groupMax` (number or formula) renders same-group header resources as one labelled
  widget of round counters on one line (the total shows as a tooltip). Each pool keeps its own `max`; the combined values never exceed
  `groupMax`. Manual input and `gain` steps clamp to the remaining room. When syncing over-full groups, earlier
  definitions keep their values and later pools are reduced (Summoning circles: `groupMax: "@level"`).
  The host does not enforce `groupMax`; no host-side gain targets grouped pools.
- **dicePool**: `{id, label, count, sides, extraByFeature?: {"Feature": number}}` declares one grouped class
  resource. An action with `rollDicePool: true` replaces its dice, rolling `count` (a supported value formula)
  plus feature-granted extras and keeping the highest `count`. Nonpositive count produces no dice.
  Each kept face is a session-duration effect with `dicePool: id` and a `counter` carrying its value.
  Prayer Dice declares `uses: {max: 1, per: "session"}`; `runActionDetailed` counts the use before rolling,
  without confirmation. Rests do not refresh it; New session does. Each die takes an independent RNG sample;
  repeated faces remain valid. The feature displays its session counter but no duplicate dice.
  The header groups values as compact dice chips, not individual resource/effect rows; each chip supports manual
  removal (**x**) and spending for Hope (**+**). Per-die mitigation reduces damage by that value and consumes the effect.
  Per-die `on: "any", audience: "any"` chat triggers add the face as a flat `addDice` expression and consume
  the source die, including on plain, damage and ally rolls. The host resolves these dynamic triggers from the
  stored die and catalog pool, not client-supplied actions. Buttons use `Prayer die: +N`, without indices.
  New session removes every unspent die. Loading older dice refreshes labels while preserving IDs and values,
  and marks the session use spent if unspent dice already exist without a counter.
- **hopeReward**: `{removeFear: 1, roll: "trait:Presence"}` offers an alternative to the
  normal Hope reward on a noncritical normal roll with Hope. The host validates ownership, trait, outcome,
  known difficulty and available Fear, and journals the Fear change, explanatory chat report and shared one-time
  reward claim together. No confirmation dialog is shown. With hidden difficulty the reward button asserts success.
  Reaction rolls never qualify; reports retain the roll's whisper audience.
- **matchingDice**: a roll option with `matchingDice: true` requests Sacred Resonance damage rules.
  `weaponRanges: ["Melee", "Very Close", "Close"]` filters eligible weapon roll options/triggers.
  Each matching kept face counts double across all damage sources, including bonus and Combo Dice;
  discarded dice and flat/critical modifiers do not participate. Original faces and base contribution totals
  remain unchanged; the full additional damage appears on the Sacred Resonance row instead of its zero
  placeholder (the host adds a row when absent). Combined total multipliers also multiply the matching-die bonus.
  The additive `hello.seraphAutomation` capability gates new host rules and alternative rewards; older clients
  retain ordinary rolls/rewards. Online Play and DM Link compatibility versions are unchanged.
- **uses**: `max` per `shortRest`, `longRest`, `rest`, `scene` or `session`. Scene uses reset when the DM clicks
  **End scene** or **New session** and on any rest; session uses reset only on **New session**. Reconnecting or
  restarting hosting resets nothing. Exhausted uses show "No uses left this scene/this session/until a rest".
  Scene-duration effects are also removable in Effects. Source-wide uses are shared by its actions/options; a roll option's own `uses` is an independent
  limit. A rest limit is not a custom resource recharge rule.
  `usesOverrides: {"feat:<Feature>": number}` raises another source's maximum while the granting feature
  is learned (Virtuoso), without resetting its usage. `grantsFeatures: ["<Feature>", ...]` refreshes linked
  catalog features on existing sheets (the Gifted Performer songs), retaining their counters.
  `groupGrantedFeatures: true` presents unambiguous linked features from the same source as sections of
  their parent on the sheet, in creation and in the browser compendium. The features remain separate
  automation sources, with independent actions, counters and chat-sharing controls. Missing or ambiguous
  children are not hidden. In a v2 block both live in `presentation` (`presentation.grantsFeatures`,
  `presentation.groupGrantedFeatures: true`) with the same meaning. Leave it unset when a grant is a separate rules feature, such as Focus.
- **Sorcerer selections:** `elementChoice: ["Air", ...]` on a foundation feature adds a required creation
  step, persisted as `element` on the choices and sheet. Existing sheets without a choice can set it once
  on the feature. The maintained Elementalist is v2: the optional enum state `element` with a set-once "Element" field
  (see [Writing a v2 entry](#writing-a-v2-entry)). Action `chooseEffects: {count, options: [{id, label, effect, chooseTrait?}]}` requires
  exactly `count` distinct choices; `chooseTrait` replaces `@choice` in a modifier's stat path with the
  selected trait (Transcendence). These are normal removable effects with configured rest expiry.
  Action `channelRawPower: <EffectDef>` chooses an active domain card and vaults it. The player chooses
  capped Hope equal to its level or the defined effect, whose roll-option values resolve to twice that
  level. The catalog's `@cardLevel` value is a selection placeholder, not a general modifier expression.
  `magicOnly: true` restricts an optional roll bonus or chat trigger to magic damage; weapon metadata and
  additive `magicdamage` / `spelldamage` source tags identify it. `magicAction: true` restricts a chat
  action to Spellcast or a magic-weapon attack. Narrative spell/target prerequisites remain table-managed.
  A trigger's `choices: [{id, label, addDice?}]` offers one popup choice and sends `choiceId` to
  `/api/feature`; the host resolves its definition, adds any configured bonus to the original result, and
  shares one per-roll claim across all choices. `damageDice: "reroll"|"double"` selects global zero-based
  `dice` indexes and sends `expectedDice` (the displayed roll snapshot) with the normal roll reference.
  The host rejects empty, duplicated, stale, out-of-range, negative or unmodifiable Combo Dice selections.
  Double requires exactly one die. Selected faces update in place with provenance notes; unaffected
  dice, flat bonuses, keep-highest rules and whole-roll multipliers are preserved. Dice edits also emit
  an action-used report with each selected face and the total before/after, respecting the original
  roll's audience; they do not create a second damage roll. Flat `addDice` bonuses report just the total,
  while actual dice retain formula/result detail. `hello.sorcererAutomation` gates these new chat dialogs;
  existing clients ignore the additive fields. Online Play and DM Link compatibility versions are unchanged.
  Sheet actions with `usesSource: false` bypass their source's shared counter (their own `uses`, if any,
  still apply); mixed action rows group the source counter with its limited actions, not bypass actions.
  Enchanted Aid's manual and chat swaps share the source's long-rest counter without limiting its d8 Help roll.
  Arcane Charge uses existing
  mitigation `defaultOn`, magic `when`, effect steps and `requiresEffect`/`endEffect` damage options.
- **actions**: normally a button on the feature/item/card. `timing: "downtime"` offers the action only as a rest
  move; `timing: "rest"` hides standalone controls for benefits handled by `rest` metadata. Missing `timing`
  retains normal behavior (`timing: "action"` explicitly preserves a GM's normal-action override);
  names, descriptions and labels do not control runtime timing.
  `downtime: {rest?: "short"|"long", consumeItem?: boolean, table?: {expression, outcomes, repeat?}}`
  restricts rest kinds or describes a dice table of text outcomes. All downtime actions add options to the existing
  slots; "additional downtime move" options such as Forager and Potioncraft Kit do not grant extra slots.
  Only explicit `rest.extraMoves` or passive `extraMoves` grants increase the number of moves.
  `repeat` rolls the number of table draws (e.g. `1d4+@instinct`). Foraged consumables are reported for GM inventory
  handling, not immediately eaten/applied. `cost` is a map of `hp`, `stress`, `hope`, `armor` or declared
  custom ids to number/formula amounts (for example `{"favor":"@spellcast"}`). HP/Stress/Armor costs mark slots;
  Hope/custom costs spend available points. Steps:
  - `clear` (`hp`, `stress`, `armor` or a custom id; `amount` number, dice string, supported formula or `all`)
  - `gain` (`hope` or custom ids), `mark` (`hp`, `stress`, `armor` or custom ids), with numeric/dice/formula amounts
  - `effect` (`{name, kind: buff|debuff, until: manual|rest|shortRest|longRest|scene|session, text, modifiers}`) adds
    an entry to the Effects tab. `name` is the concise effect label shown in action reports and the tab, not the
    item/card/feature that granted it; the granting source is tracked separately. Use `text` for the effect details.
  `actionRoll: {trait?, attack?, difficulty?}` opens the standard Duality dialog (without a trait it rolls just
  Duality Dice). `damage: {dice, fixed?, type?: "physical"|"magic"}` opens damage using Proficiency unless fixed.
  Both pay action costs only when the roll is sent and validate combined action, Experience and option costs.
  `chatOnly: true` hides an action from sheet controls without disabling its standard roll dialog.
  A host-owned payment action can set `followUpAction` to the ID of a `chatOnly` action with `actionRoll`
  in the same automation. Its committed chat report includes additive `actionFollowUp: {name, id, label}`
  metadata; only the owner's browser offers the follow-up, resolving the current active card and costs.
  Opening or canceling the follow-up does not consume it or repeat the original payment. Thought Delver
  uses this for optional deeper-thought Spellcast after paying Hope for surface thoughts. Older browsers
  ignore the report field; no compatibility-version change is required.
  `check: {dice, unless, mark: "stress"}` is a host-rolled conditional check: mark Stress unless the die equals
  the configured face (Unshakable). Its roll card includes the consequence.
  `target: "actor"` selects a campaign character and applies configured steps there, keeping costs and usage
  on the source; `"party"` applies to every actor of connected players. Target actions run on the host against
  current sheets, not client copies. An effect's `endOnSourceSevere: true` links its duration to its caster's
  Severe damage and replaces that caster's previous grant on recast. `blocksMovement: true` prevents player
  movement of that actor; DM movement is unaffected.
  `"allActors"` targets every player-owned campaign actor with a saved sheet, including the source and
  offline actors, without changing the connected-player meaning of `"party"`.
  `chatBenefits: [{id, label, steps}]` applies the action's ordinary steps to its owner and publishes
  optional ally claims in the chat report. `automation.actionBenefits: {"feat:<Feature>": [...]}` adds
  choices to that feature's report while the granting feature is learned (Maestro on Rally).
  A player chooses an eligible owned actor and may claim only one option per report, across all their
  actors/tabs. Claims at full Hope or with nothing recoverable are rejected without consuming the claim.
  Report options/eligible actors are snapshotted by the host; costs, uses, benefits and claims are journaled
  with their sheets. `actionBenefits` chat metadata includes `options`, `actorIds`, `claimedBy` and `sessionId`;
  `/api/feature` accepts `{actorId, benefitId, roll: {id, ts}}`. Historical-session claims are unavailable.
  `hello.partyFeatures` capability gates these actions and after-roll additions on older hosts.
  Effects may carry `rollOptions` and `actions` with `endEffect` to share a single consumable across
  roll types and recovery. `unique: true` replaces all previous effects with that name and offers only
  one matching option per roll dialog. Optional `die: {dice, diceByLevel?, diceByFeature?}` resolves from
  the granting actor at grant time, replacing `@die` in the effect's actions/options, never from its recipient.
  Scene-duration effects expire on **End scene**, **New session** or any rest; session-duration effects expire
  only on **New session**, not on rests, reconnects or hosting restarts.
  `distributeHope: N` opens a dialog splitting 1 to N Hope among other connected player characters; the host validates the `allocations`, free Hope slots and the 1-to-N total (Aid of the Spirits). `transferHope: true` with `target: "actor"` asks for a positive integer `amount` and an ally (Close-Knit).
  The host validates both balances and the shared use limit, then spends and grants the entire amount atomically;
  insufficient Hope or recipient capacity leaves both sheets and the use counter unchanged.
  `actionRoll.trait: "highest"` selects the trait with the highest current total modifier (Fangs; ties use
  standard trait order). `requiresEffect` gates an action and `endEffect` removes the named effect after use.
  `sendRoll.base` is optional; its `dice` may use `@tier` as the dice count (`"@tierd20"` for Howling Rampage).
  `ancestryChoice: "ancestry"|"feature"` declares a Shapeshifter downtime choice and also exposes a sheet
  button for that downtime move. An ancestry change requires a new feature choice; feature-only changes
  retain the current ancestry. `ancestryFeature` on the sheet records the retained feature; creation choices
  and testing builds also carry it. Only that feature contributes ancestry automation and creation stats.
- **Death-move actions:** optional `actions[].deathMove` is a string (`risk`, `avoid`, `spectral`, `egg`,
  `battleHardened` or `unbreakable`) that redirects the button into the host-validated death-move workflow.
  It is not a local healing/spending action. Blessed redirects to `risk`; its optional Hope spend and source
  use are paid only when the death-move dialog is confirmed. Battle-Hardened's 1 Hope cost and Unbreakable's
  d6 recovery/card vaulting are likewise host-owned, not duplicate `cost`/`clear` steps on the button.
  Cancellation, unavailable sources and rejected requests spend nothing.
- **Death-move metadata:** optional `automation.deathMove` is
  `{kind: "hopeBonus"|"hopeSpend"|"mask"|"undying"|"spectral"|"egg"|"battleHardened"|"lifeWard"|"unbreakable",
  moves?: ["risk"|"avoid"], bonus?: number}`. `moves` restricts a Hope adjustment to the listed basic moves;
  `bonus` is its numeric Hope-die adjustment. Alternative/prevention kinds do not need either field.
  Source ids/provenance and metadata determine behavior; entry/feature names are display text, not routing keys.
  Availability is checked against the current saved sheet: owned items/consumables need positive quantity,
  armor must be equipped, cards/spells must be in the active loadout, and features must be learned/selected.
  Remaining source uses and resource balances are validated by the host at execution, not just when offered.

  | Catalog source | Metadata and behavior |
  |---|---|
  | Reliquary of the Sightless Saint | `hopeBonus`, `moves: ["risk"]`, `bonus: 1`; +1 Risk Hope. |
  | Phoenix Feather | `hopeBonus`, `moves: ["avoid"]`, `bonus: 1`; +1 Avoid Death scar check. Multiple copies do not stack. |
  | Hallowed Heroplate / Blessed | `hopeSpend`, `moves: ["risk"]`; optional chosen Hope spend adds that amount to Risk Hope, once per long rest while equipped. |
  | Mask of the Dance Master | `mask`, `moves: ["risk","avoid"]`, `bonus: 1`; optional one-token payment from `death-mask` grants +1 Hope after wearing confirmation. Persistent pool starts at 0 and caps at 4. |
  | Reanimated / Won't Stay Dead | `undying`; a failed Risk result may be converted to success after confirming one permanently marked HP. |
  | Order of the Ghost Slayer / Spectral Form | `spectral`; alternate death move clears 1 HP and creates the host-owned spectral effect. Physical mitigation requires that effect. |
  | Cathartoid Egg | `egg`; consumes one egg and persists the narrative transformation, without inventing HP recovery or changing the character build. |
  | Battle-Hardened | `battleHardened`; active card, 1 Hope, once per long rest, clears 1 HP instead of a death move. |
  | Life Ward | `lifeWard`; the normal targeted action spends 3 Hope to grant an ally the protected effect described below. |
  | Unbreakable | `unbreakable`; active card, host rolls d6 recovery when the last available HP is marked, then vaults that card. |

  Mask token gain is deliberately manual: confirm a living creature died within Melee range, then use Gain
  Mask token. GM-approved counter adjustments correct the 0–4 pool. Other health-related Mask rolls and token
  spending remain manual; the general action-roll dialog must not silently offer/spend these death-move tokens.
  Wearing the Mask and Life Ward's ally/Close-range requirement are table-confirmed, not inferred from coordinates.

  Risk uses host-owned raw Hope/Fear d12s. **Raw matching dice are critical**, regardless of Hope adjustments;
  otherwise **adjusted Hope >= Fear** is ordinary success. Recovery uses adjusted Hope, split between HP and
  Stress by a sender-only, one-time chat claim; critical recovery clears all recoverable HP and Stress.
  Death rolls do not offer ordinary action-roll Hope/Stress rewards or reactions. Avoid Death compares adjusted
  Hope to level for its scar check. Won't Stay Dead preserves the raw dice and adjusted recovery value; converting
  the last available HP to permanent HP instead ends in death and offers no recovery.
  Permanent HP markers persist separately from normal marked HP and cannot be cleared by healing or rests.
  Scar markers separately reduce Hope capacity and persist through rests/reloads; their adjustment is GM-approved.
- **Death-related sheet fields:** `CharacterSheet.longRestRevision` is a nonnegative, monotonically increasing
  integer incremented on each completed long rest. The host uses the caster's revision change to remove all
  wards granted by that caster, including wards on offline/cross-owner targets; the target's long rest does not
  expire another character's ward.
  `pendingDeathRoll: {id, ts}` identifies the pending Risk It All roll and its timestamp for a one-time recovery
  claim. Ordinary manual HP or Stress recovery through a sheet save invalidates that pending claim, preventing
  duplicate recovery when older clients use manual controls instead of the chat claim.
  `permanentHp` is the number of permanently marked HP slots, **not a reduction of maximum HP**; those slots
  remain marked and unavailable for recovery. `spectralBlocked` records Spectral Form's trigger-specific
  exclusion when the form ends from marking the last available HP, so the ensuing death move must use another
  option. `deathNarrative` is a persistent string recording narrative death/transformation outcomes such as
  Cathartoid Egg; it does not itself heal HP or alter the character build.
- **Death-related effect fields:** effect definitions optionally carry `lifeWard: boolean`, `spectralHp: number`
  and `phaseMovement: boolean`. Absent/false flags have no special behavior.
  `lifeWard: true` identifies a ward owned by its **caster**, even though the effect is stored on its target.
  Configure it as `kind: "buff", until: "manual"` so the target's rest does not expire it; the host records caster
  ownership and ends the caster's previous ward on recast or the caster's long rest. Offline/cross-owner targets
  are supported. At the target's full-HP death trigger (damage or manual sheet save), the ward clears 1
  recoverable HP instead of a death move and consumes itself. Costs, target effect and chat are saved atomically.
  `spectralHp` records the host's marked-HP baseline immediately after Spectral Form's initial 1 HP recovery;
  further HP clearing ends the form. Marking all available HP also ends it and requires a different death move,
  excluding Spectral Form for that trigger. `phaseMovement: true` permits actor-token movement through walls
  and closed doors, while pause, ownership, finite-position and map-limit checks remain enforced. These fields
  are set on the host-created Spectral Form effect, not a separate local action effect. Shunting out of solid
  objects when the form ends remains GM-controlled; wall-segment maps cannot establish solid interiors.
  The extension advertises optional `hello.deathMoveOptions`; the basic `hello.deathMoves` endpoint remains
  available to older clients. All fields are additive; neither Online nor DM Link compatibility versions change.
- **rest**: optional `{extraMoves, longMovesInShort, passives, modifiers}` on any automation source.
  A downtime action with `downtime.additional: true` gets its own optional restricted slot, containing only that
  action, rather than consuming a normal move or granting an unrestricted extra move.
  `actions[].mutagens` declares `{traitBonus, traitBonusByFeature?, maxBenefitsByFeature?, extraBenefitCost?,
  benefits: [{id, requiresFeature?, effect}]}`. Its rest pick adds
  `mutagens: {increase, decrease, benefits: [id]}`. The two traits must differ; benefit ids must be distinct,
  unlocked and within the feature-derived limit. Brewing executes after rest refresh/recovery; selecting more
  than one benefit pays `extraBenefitCost`, and its HP cost becomes an `until: "rest"` effect with `lockedHp`.
  That effect cannot be manually dismissed. Permanent HP plus active `lockedHp` sets the healing/pip floor,
  including host-applied healing, death recovery and downtime rerolls. Old rest-duration locks release before
  that rest's recovery; newly brewed buffs and locks last until the following rest. Skipping brewing still
  expires old buffs. Sheet saves retain locks unless a short/long rest was completed.
  Testing-build changes also retain HP locks until rest, even when their originating feature is removed.
  `extraMoves` grants unrestricted additional slots; `longMovesInShort` allows one long-rest move in a short rest.
  `passives` contain `{id, label, defaultOn, rest?, cost?, steps?, extraMoves?, reroll?, consumeItem?, move?, bonus?, condition?}`.
  These are inline opt-in/out checkboxes with source-scoped ids. Extra-move costs are paid when confirming;
  move-specific benefits/consumption apply only when that move is selected. `condition` is `armorMarked` or
  `noRecovery`; `reroll` keeps the higher of two downtime results. `modifiers` contain
  `{move, rest?, target?: "ally", bonus?, steps?, note?}` for benefits triggered by base rest moves.
  Only owned inventory, equipped weapons/armor, active domain cards/spells and learned features contribute.
- **restReroll**: `true` offers explicit per-die buttons on current-session short-rest chat reports (Oasis),
  including other characters' reports. New reports carry optional `actorId` and `restDice` metadata with the
  expression, result and report-line index; recovery dice also record the affected resource and remaining recovery.
  The host keeps the higher roll, applies only the additional recovery (respecting the original recovery cap),
  and journals the changed sheets, source usage and original report together. Oasis declares
  `uses: {max: 1, per: "rest"}`, shared across all reports for that character; its buttons disappear when spent
  and return after the character rests. Each die can be rerolled once. A formatted action report announces the
  original, rerolled and kept results and actual additional recovery. Report updates use
  additive `chatUpdate` messages; historical reports and older clients without metadata remain readable.
- **Action report titles:** feature reports use sheet feature `source` provenance to name the originating
  community, ancestry, class or subclass, followed by the feature and action, omitting adjacent duplicate names
  (for example `Hearthborne - Close-Knit`). Item/card names remain their own sources. Browser and host reports
  use the same convention; a repeated name followed by a parenthetical qualifier, colon or spaced-dash suffix
  replaces the shorter name rather than duplicating it. Roll-option labels use this convention too
  (for example `Orderborne - Dedicated (Hope d20)`). The readable `ACTION USED` chat format is unchanged.
  Host-generated reports from chat reactions and downtime rerolls also attach `rollSource: {name, text, source}`
  from the activated feature, not the original attack's weapon. Snapshots retain the feature description and
  origin in saved history even after later sheet edits; names/origins are bounded to 240 characters and text
  to 16,000. Reactions preserve the original roll's whisper recipient.
- **rollTriggers**: optional array of {id, label, on, when?, die?, matchResource?, cost?, steps?, reroll?, advantage?, description?} shown as buttons under rolls in chat. `audience` defaults to `"self"`; `"ally"` offers it on other players' rolls and `"any"` on both. `on` is `duality`, `action`, `attack`, `spellcast` or `trait:<Name>`; `when` is `always` (default), `fear`, `hope`, `failure` (shown on every roll, since players never know the difficulty), `hopeDie` (with `die`) or `dieMatches` (a Duality Die equals the number in the `matchResource` pool). `outcome: "hope"` changes the original roll's outcome without changing dice or total; Hope/Fear-dependent buttons and outcome badges read that override, while equal dice remain critical. `requiresEffect`/`endEffect` gate a trigger on, and end, an active effect (Ranger's Focus). `on` may also be `card:<Card Name>` for a domain card's own Spellcast roll. A trigger with `damage: {dice, fixed?, extraDice?, type?}` opens the damage dialog (`fixed` uses the dice count as written, otherwise it scales with Proficiency; `extraDice` adds Proficiency dice) and only pays its cost/steps when the damage is sent. Actions may carry their own `uses: {max, per}` (per-action limit) and `sendRoll: {dice, base: 'evasion', label}` which posts a plain roll to the chat without changing the sheet (I See It Coming). Spell cards only get a Spellcast button when their text asks for the roll. The roll dialog uses Advantage / Normal / Disadvantage buttons and a Critical checkbox for damage. `reroll` `hope` rolls a new Hope Die; `duality` repeats the roll, with any trigger-added advantage or disadvantage die sized automatically from the roller's active rules. Rerolls produce only a roll card, never a duplicate action message. Attack rolls also get a Damage button that behaves like the sheet's, including configured ancestry weapons.
- **Roll rewards:** `outcome: "hope"` never grants Hope automatically. The original roller claims +1 Hope
  from the updated chat card, once per roll. Critical rolls instead claim +1 Hope and clear 1 Stress.
  At maximum Hope, only criticals with marked Stress can still claim; no-benefit claims stay unconsumed.
  The host persists claims and character changes together; older hosts/history do not expose claim buttons.
  `rollTriggers[].addDice` rolls additional dice on the host after the original action, paying costs once
  and updating the saved roll's expression, dice, total and breakdown through additive `rollUpdate` fields.
  Original Hope/Fear dice and outcome are unchanged. Heart of a Poet uses this for its 1-Hope d4.
  Effects may also carry `rollTriggers`; the host resolves their definitions from the learned granting
  feature, not from editable effect metadata. `rollSection: "result"|"feature"|"other"` chooses the chat
  button group: primary roll results, secondary effects of the feature that made the roll, or indigo
  triggers from other features. Without it, triggers bound to their own roll (`on` starting with `card:`,
  `feat:`, `featureAction:` or `option:`, `damageSource`, or a roll tagged with the trigger's feature key)
  are `feature`, or `result` when they roll damage (`damage`, `resourceRoll`, `spentTokenDamage`); all
  others are `other`. `dualityDieBonus: {die: "hope"|"fear", value: number}`
  adjusts that die and the total on the finished roll, preserving its original face in the host's saved roll
  and identifying the adjustment in the breakdown. Equal adjusted dice are a critical success. The
  `hello.dualityDieBonus` capability gates these buttons on older hosts. `requiresEffect` and `endEffect`
  make both choices share one consumable effect (Contacts Everywhere).
  A trigger's `weapon` restricts it to the named attack weapon. `tokenGain: {resource, max}` asks for a positive
  integer `amount` through a styled in-app popup with inline validation and Cancel/Feed controls (no browser
  prompt). Cancellation spends nothing; request errors stay inline with input retained for retry.
  The feature request adds it to the capped pool atomically with the cost and per-roll
  claim (Feed); hit success and ability to bleed are player-confirmed. `when: "hopeOrCritical"` includes equal
  Duality Dice (Wolf Form); existing `when: "hope"` continues to exclude criticals.
  `on: "damage"` offers a reaction on damage results, including single-die rolls, without inventing
  Hope/Fear dice or offering Duality-only reactions. Damage triggers use `when: "always"` (default);
  the host enforces the roll kind, ownership, costs and one use per roll (Death Strike).
  `weaponAttack: true` requires an attack source with a named weapon (Marked For Death, Toxic Concoctions).
  Success, target state and damage severity remain player-confirmed, not inferred from dice or prose.
  `excludeRolls: ["attack"]` suppresses a trigger whenever any excluded target appears in the roll source,
  even when its `on` target also matches. Both browser and host enforce this for Stealth Expertise,
  including reactions to allies' attacks; non-attack Fear action rolls remain eligible.
- **Reaction rolls:** the existing comma-separated roll `source` uses `reaction` instead of `action`,
  retaining trait/spellcast targets. `roll: "reaction"` gates optional bonuses and modifiers to reaction rolls;
  `on: "reaction"` gates chat triggers. Declare separate entries for bonuses explicitly applying to both kinds.
  The host never offers or accepts standard Hope/critical Stress-clear rewards for reaction rolls.
  Quick Reactions is a reaction-only option, not a standalone Stress-spend action; Anchoring Hook is an optional
  reaction advantage with its forced-movement condition player-confirmed. Missing reaction-only equipment options
  are refreshed from the catalog without overwriting existing customized option ids.
  Gifted applies to action/reaction/damage, and empty Feed tokens impose disadvantage on action/reaction;
  Feed's Fear d20 remains action-only. Other reaction-related content (Mucin of Slipperiness restraint resistance,
  Wraith Trap's stored spirits/psychic condition, Repudiate, Counterspell and Attack of Opportunity)
  remains manual where no roll automation is declared; use the relevant trait's Reaction mode.
  No new required message field or compatibility-version change; old rolls without `reaction` retain their behavior.
  Hideous Retribution declares an `actionRoll` with `trait: "spellcast", reaction: true`.
  Its `incomingDamage`/ally trigger opens that same card action on host-tagged incoming-damage chat reports;
  its Stress-paid damage is offered only on the matching `featureAction` reaction result.
  Ordinary damage reports also send `incomingDamage: true` and `actorId`; the host validates actor ownership
  before forwarding the marker. Negated damage is not marked. Umbral Veil and Dark Army use card-level
  `uses` matching the host's persisted usage keys, with `usesSource: false` on token-spending controls.
- **Dread follow-ups and effects:** `selectAmount` with `resource: "hp", heal: true, min: 0`
  selects adversary-marked HP without charging a resource and clears that many caster HP (respecting healing
  floors). A `damageSource` trigger must match the damage result's `rollSource.name`; `usesSource: false`
  allows Siphon Essence healing after the long-rest damage use. `endOnAction: true` removes an effect
  after a committed action, not reactions or damage; combine with `until: "scene"` for Spectral Mist.
  Its passive physical `negate` mitigation applies equally to the caster and chat-benefit recipients.
  `whileEffect` binds Umbral Veil tokens to its scene buff; `tokenResource` removes Dark Army at zero fiends.
  Host-owned damage with `count: "spellcast"` uses current total Spellcast instead of Proficiency, preserving
  the flat bonus once. Damage roll options can use `@fear` in their dice count (Avatar of Terror);
  zero Fear adds no dice. Invoke Torment uses the same no-reroll, separately attributed doubled-total
  breakdown as Smite. These are additive catalog/Online Play fields; no settings or DM Link version change.
- **rollOptions**: optional array of `{id, label, roll, value?, dice?, diceByLevel?, cost?, steps?, description?,
  uses?, consumeItem?, weapon?, effect?}`. `effect` (`{name, kind, until}`) is started by the first roll that ticks
  the option (paying its cost); while that effect is active the option is pre-ticked and free. Entries that support
  standalone activation define an `activate` action with the same cost and effect. `consumeItem` options on
  inventory items (the "+1 to next <trait> roll" potions) are listed unticked and use up one item when ticked. These are **opt-in**, situational additions offered together in the matching roll popup,
  not always-on modifiers or immediate resource-spending buttons. `value` is a numeric/formula flat bonus,
  `dice` extra dice, and `diceByLevel` supplies level-threshold overrides with `dice` as the fallback
  (Patron Die: d6 initially, d8 from level 5). Targets are the roll targets listed above.
  Validate combined selected costs/uses before sending; pay, consume stock and apply steps only after successful
  WebSocket send, never on cancellation or a failed/disconnected send. This confirms sending, not host acknowledgement;
  no rollback protocol is implied. `consumeItem: true` explicitly consumes a consumable;
  options on reusable items default to **not** consuming stock. A description is an applicability requirement,
  not a target/range detector. Choosing between mutually exclusive alternatives (Elementalist, Cruel Precision)
  remains the player's responsibility.
  `weapon` is `source`, `primary`, `secondary` or `any`; weapon-owned options default to `source` (the selected
  weapon must be the option's source). Paired/Double Duty/Focused explicitly use `primary`, so an equipped
  secondary weapon can grant its bonus to primary-weapon damage. Nonweapon sources have no weapon restriction
  by default; other weapon-local options retain the `source` default.
  `defaultOn` preselects an option. `advantage: "advantage"|"disadvantage"` suggests the corresponding roll mode
  when toggled; players may override it. `ignoreDisadvantage: true` omits a selected disadvantage die and explains
  this in the breakdown (Surefooted). `requiresEffect` only offers the option while the named effect is active.
  A primary/secondary restriction also applies to nonweapon sources such as Ignition, not to unrelated damage.
  `hopeDie: 20` replaces only the Hope d12 with a d20 (Dedicated), retaining the Fear d12, modifiers and normal
  Duality outcomes/rewards. `input: {label, default, min, max}` accepts an integer flat bonus (Found Family:
  ally Experience, default +2). `quantity: {resource, label}` accepts a positive integer up to the available pool,
  multiplying the option's flat bonus, added dice count and all costs by that quantity (Know the Tide, Slayer). Invalid quantities block
  sending; cancellation and failed sends spend nothing. Source-wide uses remain shared with sheet actions.
  `fearDie: 20` independently replaces the Fear d12 with a d20 (Feed); Hope and Fear can both be d20.
  `resourceEmpty: "<id>"` offers an option only at zero tokens. Combined with `defaultOn` and
  `advantage: "disadvantage"`, it suggests hunger disadvantage without removing the player's override.
  Actions and triggers accept the same `requiresResource` (above 0, not spent) and `resourceEmpty` gates; the
  sheet blocks them with "Requires <label>"/"Only while <label> is empty", and the Online Play host rejects
  feature action/trigger requests that fail either gate (Deathly Warrior, Hopeful Strike, Hallowed Hope).
  `dice` and its replacements support `@tier` as a dice count (`"@tierd4"`).
  `diceByFeature: {"Ambush":"@tierd6","Backstab":"@tierd8"}` replaces the dice when the character has
  that learned feature; the last matching entry wins. This keeps subclass upgrades in JSON.
  Wizard Face Your Fear uses the same mapping for Fueled by Fear (2d10) and Have No Fear (3d10).
  `experience: {resource: "stress", multiplier: 2}` on a duality option requires a selected Experience,
  replaces its 1 Hope cost with 1 Stress and doubles its modifier (Adept). This replacement cost is
  included in combined affordability checks, not duplicated in the option's `cost`.
  Automation-level `experienceRefund: {dice: "1d6", min: 5}` automatically rolls when submitting
  an Experience-backed roll (Honed Expertise). The client-local die and refund outcome appear in a
  zero-value breakdown entry, without affecting the action total. A qualifying result refunds the
  Experience cost only, including Adept's Stress; unrelated selected-option costs remain payable.
  Affordability is checked before the refund roll. Cancellation and failed sends pay nothing.
  Refunding Adept Stress is an intentional extension of Honed Expertise's printed Hope-only rule.
  Passive modifiers support `hopeMin: 2`, evaluated live for both derived stats and their breakdowns
  (Conjure Shield's `evasion` modifier with `value: "@proficiency"`).
  Thrive in Chaos uses an ordinary `on: "damage"` roll trigger costing 1 Stress; the existing host
  action validates the damage message, pays the cost and posts the feature report. Successful-attack
  and additional target HP conditions remain player-confirmed.
  `diceConditions: [{feature?, unmarkedHp?: {min,max}, dice?, dieSize?}]` applies matching overrides after
  level/feature scaling. `dieSize` changes the die faces without changing the scaled dice count.
  Actions/options support `costConditions: [{feature?, unmarkedHp?: {min,max}, cost}]`, merging matching
  resource overrides into the base cost. Bounds are inclusive and re-evaluated from current HP.
  Passive modifiers support `requiresEffect`, including stat breakdowns. Roll options also support
  `excludeRolls` to hide an option whenever an excluded roll target is present. This prevents applying Wolf Form's
  bonus twice on an attack already receiving its die and keeps Underborne Low-Light Living off attack rolls.
  `actionRoll.trait: "spellcast"` selects the character's Spellcast trait and includes `spellcast` plus the
  feature key in the roll targets. `rollTriggers.when: "success"` requires a known difficulty, supplied by
  `rollTriggers.difficulty` or the original roll; raw matching Duality dice also succeed. Browser and host
  both enforce the result, while existing `failure` triggers retain their table-confirmed semantics.
  `multiplier: 2` doubles the entire damage roll after bonuses and critical damage, never the number of dice.
  It does not stack with another doubling option. The host advertises `hello.rollMultipliers`; older hosts
  block sending this option with an update-required message. The bounded expression form is `(expression)*2`;
  named contributions use the same multiplier, which the host validates and applies to the actual rolled dice.
  Browser and DM chat show the multiplier separately from flat modifiers, preserving raw and discarded dice.
  Damage dialogs for spells also include ordinary `damage` options.
  Marked For Death gates its optional bonus with `requiresEffect`; its effect expires on a rest and must be
  removed manually when the adversary dies or the GM spends Fear. First Strike's first-success condition and
  Death Strike's Severe-damage condition remain manual. True Strike's chat and sheet actions share source uses.
  Fear Leaf uses `input` for the attack's Fear Die result (1-20), not the GM Fear pool or a new roll.
  `input.source: "attackFear"` prefills it from the attack chat card whose Damage button was clicked.
  The value remains editable and the option stays unticked; direct sheet damage or missing/invalid context
  uses `input.default`. Other numeric inputs are unaffected; context is not retained between dialogs.
  Fear Leaf and Leech Weed options each cost one poison token; Afflict with poison is an alternative way
  to spend a token for a poison, not an additional required payment.
- **damage**: `{extraDice: number, dropLowest: number}` on a weapon changes **only that source weapon's base
  damage dice**, never bonus dice from coatings/options or another equipped weapon. Powerful/Massive use
  `{extraDice:1, dropLowest:1}`. Roll one extra weapon die and discard the lowest before adding the unchanged
  flat bonus and independent bonus dice. The host's kept-dice expression is `NdSkhK` (for example `4d6kh3+6`);
  chat records all rolls and the kept total. An unattached Greatstone does not grant this to any carried weapon.
  Optional `onesAs`, `explode` and `label` are host damage rules described under Weapon feature metadata.
- **creation**: additive `{hp?, stress?, evasion?, domainCards?, domains?, experienceBonus?}`; numeric slot/evasion/card allowances
  and optional extra accessible domain names. Apply through the Character Mancer once, not as repeating resource
  gains. Whole/mixed-ancestry feature selection must respect which feature was chosen. Endurance, High Stamina,
  Nimble, Prepared, Battlemage and At Ease are data-driven; Stoneskin remains a passive Armor Score/threshold bonus.
  `experienceBonus` asks the player which creation Experience permanently receives the bonus (Purposeful Design).
- **manual**: optional array of guidance strings for table-confirmed prerequisites and manual adjustments.
  These notes do not execute operations or replace the original descriptions, which stay visible.
- Armor automatically sets damage thresholds (base major/severe + level; unarmored level and 2x level) and the armor
  slots from the armor score.

### Druid forms and elements

`Beastform.automation.beastforms` contains the 24 categories with tier, examples, trait/bonus, Evasion,
attack damage/range, advantages and feature automation. `evolved` specifies eligible base tiers and additive
damage/trait/Evasion upgrades; `increaseDie` upgrades the main attack die. `hybrid` specifies category,
advantage/feature counts and extra Stress. Hybrid source categories are distinct ordinary categories, excluding
composite Legendary/Mythic entries; advantages and features are deduplicated by name. `beastform: true` and
`evolution: true` actions open the picker, validate every selection before paying, and Evolution selects its
additional trait. A form effect has `beastform`, `weapon`, and temporary `features`; equipment is never overwritten.
Temporary features participate in passive stats, roll options, actions and mitigation and appear only while
their effect is active. `actionRoll.trait: "beastform"` uses the active form's attack trait, including in hybrids.
Action-created effects from a Beastform feature inherit that form as their `requiresEffect` parent.
On-hit form features are `rollTriggers` with `weaponRange: "Melee"` (checked against the form attack on web and
host) or `on: "feat:<Feature>"` for features that roll their own attack. `automation.beastformFree: ["<Form>"]`
on an equipped item skips the base Stress cost of transforming into that ordinary form (Puddleduck's Fins);
Evolution still pays. An action `assumeBeastform: { "form": "<Form>", "until": "scene" }` lets any character
transform into that catalog form after paying the action cost (Yeti Coat → Powerful Beast); evolved and hybrid
forms are rejected.
In v2 (task J1) each category becomes a `form` declaration of the `beastform` family (a feature named Fragile carries the
Major-damage end as its `ends`), `beastformFree` a `formWaiver {group, forms}`, and the actions a `transform {group, label,
evolution?, form?, catalog?, stress?, duration?}` step; the composed effect carries `weapon`, `features` and
`transformation {label}`. See "Transformations (J1)" in `AUTOMATION_V2_SCHEMA.md`. Puddleduck's Fins and the Yeti Coat are
v2 in the catalog; the Druid class stays v1 until its Armored Sentry features convert.

Effect `group` replaces other members of the group; `requiresEffect` expires a child when its named parent
ends. `endOnDamage` is a minimum resolved severity (2 Major, 3 Severe), including mitigated damage whose actual
HP marking is capped. Forms also drop on the last HP. Domain-card spells are blocked during Beastform; existing
spells remain active. Bird's-Eye View retains its per-rest counter across form changes. Unconditional thresholds
come from temporary features; situational advantages, Pack Hunting, Takedown, Rampage and Vicious Maul are
player-selected options. Each form's advantages use one `duality` option listing all applicable activities.
Venomous Bite/Strike poison and Elemental Incarnation Fire retaliation use `sendRoll` for an unmodified 1d10
without a damage-options dialog. Poison is a separate direct physical damage roll when the target acts,
not an optional bonus to the initial hit. Deadly Raptor sets additive `damageRules.rerollBelow` to Proficiency; the host rerolls
each eligible damage die once, counts rerolls against its dice cap and annotates the breakdown. It is gated by
`hello.druidAutomation`; unsupported hosts do not silently ignore the rule. The same capability gates form,
channel and aura actions. Compatibility version constants are unchanged.

`channel: "<Element>"` actions start exclusive rest-duration channel effects ending on Severe damage.
Owned `channelBenefit: {element, effect}` metadata grants the matching Dominion effect at channel time.
`aura: true` selects the matching `Elemental Aura: <Element>` feature's effect, requires channeling and spends
the once-per-rest use. Switching channeling ends an aura rather than transferring it. Effects and conditional
buttons have exact, unique names (`Channeling: Fire`, `Elemental Aura: Fire`, `Elemental Dominion: Fire`, etc.).
The host synchronizes Earth aura grants to every saved player-owned sheet, including offline actors and the
caster. Each grant offers an unchecked, non-stacking `trait:Strength` +1 option; players confirm Close range.
Grants end when their source aura ends, not when another druid's aura ends. Fire Dominion adds one damage die
to Proficiency-based damage pools (`damage.proficiencyOnly: true` excludes fixed-dice retaliation and poison).
Earth Dominion uses mitigation `markedHpOnly` to roll per HP actually about
to be marked (after the remaining-HP cap), subtracting one HP for each 6; Air grants +1 Evasion.

`report: {amount?, dice?, text}` posts a local action consequence with `{amount}` substitution: Clarity uses
the effective Instinct value and Warden's Protection rolls its ally count. Regeneration is a host-resolved
`target: "actor"` action with a `1d4` clear-HP step; reports include both the rolled healing and actual recovery.
Cannonball uses existing chat benefits with `exclusiveClaim: true` (only one throwing ally per invitation).
`allowSourceOwner: true` permits another actor owned by the initiating player, never the initiating actor.
The claim grants temporary Cannonball Throw features; `featureAction: {name, id}` opens the selected Agility
or Strength attack on the throwing ally's own sheet. Damage uses that ally's Proficiency; its temporary effect
ends after damage or at scene end. An interrupted throw remains available in Effects. Ordinary healing/song
claims retain their prior per-player behavior.

## Saved automation state

Saved sheets carry an opaque per-sheet `instanceId` on top-level feature, heritage, card, weapon, armor and
inventory rows, and an `automationState` object with source-namespaced resources, counters, state values, entities
and modes. Both are assigned and refreshed automatically when a sheet is loaded or saved; catalog entries never
contain them. An `instanceId` is never reused, so a reacquired item or card starts with fresh state; shared offers,
transfers and stacking ignore it. During the automation v2 migration, the existing sheet fields (`usage`,
`resources`, `knownStances`, `element`, effect counters and so on) remain authoritative for v1 sources and
`automationState` mirrors them; a v2 source owns its `automationState` record, which is seeded once from those fields
when the source first becomes v2 (character pools stay in `resources`). If saved `automationState` is invalid or from a newer app version, the sheet shows a load warning
and keeps it unchanged. HP, Stress, Hope and Armor stay ordinary sheet tracks. The format and legacy mapping are in
[`AUTOMATION_V2_SCHEMA.md`](AUTOMATION_V2_SCHEMA.md#persisted-automation-state).

## Maintenance and validation

Maintain entries and automation directly in `dmmap-daggerheart/*.json`; do not infer conditional rules from prose.
Keep ids unique within each category (the v1 archive of rewritten entries is keyed by them), preserve the documented
version-1 envelope, and ensure automation references declared resources and uses supported field shapes. After a change
to v1 automation or to the converter, run `npm run automation:rewrite-catalogs` in `web` (see
[Which maintained entries are v2](#which-maintained-entries-are-v2)). The catalog is application content, not campaign/user data.
Schema fields remain additive/optional in format version 1; old catalogs/clients retain their existing fields. This
is not a remote/online compatibility-version change. No new application setting is introduced.

The browser regression fixture `web\checks\automation-runtime.html` runs with the existing Vite dev server
(`npm run dev` in `web`, then open `/checks/automation-runtime.html`). It checks cancel/disconnected-send behavior,
combined costs and independent limits, Powerful capability gating, the Patron Die upgrade and editable Favor UI.
