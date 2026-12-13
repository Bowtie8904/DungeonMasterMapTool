# Daggerheart automation v2 schema reference

This is the normative technical reference for the Daggerheart automation model. It defines catalog shapes, validation,
the runtime and the host contract. The product-level design decisions are in [`AUTOMATION_V2.md`](AUTOMATION_V2.md); the
catalog author's view of the data is in [`DAGGERHEART_DATA.md`](DAGGERHEART_DATA.md).

The sections are grouped by topic: the catalog envelope and its loading, triggers and steps, effects, damage and mitigation,
entities and linked characters, rest and character lifecycle, resources and saved state, expressions, the runtime and host, and
presentation and texts. Where a section names a "v1" field, it is the retired automation format the primitive replaced, for
orientation only: that format is neither converted nor run (see [Catalog loading](#catalog-loading)).

**How to read this reference.** It is a lookup reference, not a tutorial: read the [Concepts](AUTOMATION_V2.md#concepts) part
of `AUTOMATION_V2.md` first (vocabulary, a worked example, the rule run flow and a suggested reading order), then look up the
section of the trigger, step or subsystem at hand. Field lists use the notation `step {required, optional?}`; codes in
parentheses (`context`, `reference`, ...) are the diagnostic codes both validators report. Function, class and file names in
backticks refer to code in `web/src` (TypeScript) and `src/main/java/dmmt` (Java).

**Contents.**

- [Envelope and loading](#envelope-and-loading): schema artifacts, catalog loading, rules, source scope and templates.
- [Triggers and steps](#triggers-and-steps): the step primitives, the roll pipeline, before-roll and posted-roll dice changes,
  per-roll and chat claims, special card actions.
- [Effects](#effects): the effect lifecycle, DM custom effects, watch rules, effect groups and tags.
- [Damage and mitigation](#damage-and-mitigation): incoming damage, stored rolls, mitigation dialog controls.
- [Entities, cards and linked characters](#entities-cards-and-linked-characters): entities, companions, transformations, card
  borrowing and vaulting, linked grants, Help an Ally, Tag Team, Group Action and Reaction Rolls, host-linked actors.
- [Rest, downtime and character lifecycle](#rest-downtime-and-character-lifecycle): rest and downtime actions, resets, death
  moves, creation and ancestry choice.
- [Resources and state](#resources-and-state): consumables, persisted automation state, shared pools, dice pools.
- [Expressions](#expressions): the grammar, values and bounds, and public expression evaluation.
- [Runtime and host](#runtime-and-host): the runtime, host batch transactions, the host evaluation subset and automation accessor.
- [Presentation and texts](#presentation-and-texts): machine markers, required texts, entry-specific texts, sheet UI surfaces.

## Envelope and loading

### Artifacts and load boundary

- `src\main\resources\daggerheart\automation-v2.schema.json` is the shared Draft 2020-12 structural schema, also available as a
  Java classpath resource. `web\src\automation\schema.ts` fixes the matching TypeScript types.
- `loadCatalog(input, options?)` in `web\src\automation\catalog.ts` accepts JSON text or a parsed JSON value. It validates
  version-2 input and returns an independent version-2 document. Missing, string-valued and unsupported versions fail; no version is
  guessed. `validateCatalog` accepts only version 2 and validates without mutating its argument.
- JSON text loading rejects duplicate keys, including escaped spellings of the same key. Errors throw `CatalogValidationError`
  with `diagnostics[] {path, code, message, category?, entryId?, entryName?}`. `path` is an RFC 6901 JSON Pointer; expression errors
  additionally identify a 1-based column. No coercion, automatic defaults, dropped properties or partial converted result are
  returned.
- The envelope is `{format: "dmmap-daggerheart", version: 2, category, label?, entries, templates?}`. Categories are the nine
  existing categories; subclasses are entries in `classes`. Entry `id` and `name`, nested `features[]`/`spells[]` names, and all
  their explicit `automation` positions are checked.
- Automation, steps, triggers, templates, expressions and handler signatures are closed shapes: unknown fields are errors.
  Non-automation catalog/entry metadata is opaque JSON and is preserved, including artwork, category statistics, legacy
  `_catalogFeatureId` identities and `_editorOriginal` snapshots written by the retired catalog editor. Arbitrary metadata
  containing an `automation` key is **not** an executable source. This schema is not a replacement for all category-specific content
  validation.
- v2 sources run only through the runtime ([Runtime](#runtime)); the sheet surfaces ([Sheet UI
  surfaces](#sheet-ui-surfaces)) hand staged results to an injected commit callback, while host commits use the [host batch
  contract](#host-batch-transactions). Saved generic state is described under [Persisted automation
  state](#persisted-automation-state).

### Catalog loading

An automation object with its own `rules` property is an automation block. `loadCatalogSources(input, options?)` (and
`loadCatalog`, which returns only the catalog) accepts a `version: 2` envelope only, validates every block together and returns
`{catalog, sources}`, each source report holding its JSON Pointer and, for an entry, its ID and name. A source without `rules`
(the retired version-1 format, including `{}`) fails with diagnostic code `v1-source`; a block that also carries version-1
fields fails the closed shape check.

The browser uses a downloaded compendium category as served and does not validate it on download: validating every source of
every category cost most of a second on each character sheet in the DM app's WebView. Each source is validated where it is
used: the sheet's dispatch validates a source before running it and reports an invalid one on that source.
`compendiumProblems(category)` validates a whole category on request with `loadCompendiumFile`
(`web/src/daggerheart/catalog-loader.ts`), which never throws for invalid automation:

- A `version: 2` envelope is validated in full; when that fails, its own (non-source) problems are reported and every source is
  validated on its own, so one invalid source never fails another. Any other envelope has been checked by the host; its blocks
  are validated the same way (catalog templates only in a version-2 envelope).
- Each source is routed `v2` (validated, runs in the runtime), `invalid` (a block that fails validation: it stays in the file,
  and the sheet's dispatch reports it on that source and refuses to run it) or `v1` (no `rules`: kept verbatim, runs nowhere).
- Every `invalid` or `v1` source is a `problem` attributed to the served file (category, entry ID and name, JSON Pointer); the
  compendium keeps them per download once requested (`compendiumProblems`). A `v1` source's problem has code `v1-source`.
- Nothing is converted, here or anywhere else. A sheet row or stored effect whose automation has no `rules` shows
  `UNSUPPORTED_AUTOMATION` (`catalog.ts`) on the sheet; its data is kept as it is.

### Rules, source scope and templates

An automation block is `{rules: Rule[], notes?: string[], texts?: Texts, presentation?}`. A rule is
`{id, trigger, condition?, label?, description?, texts?, presentation?, steps}`. `notes` are non-executable
table guidance. `texts` holds the presentation-only fields, allowed placeholders and
cost-appending semantics from `DAGGERHEART_DATA.md`; unknown fields/placeholders fail validation.
User-invoked rules require a label, and every rule must set the texts the app shows of it (see [Required texts](#required-texts)).
Conditions are booleans or `{expr: "..."}`, never truthy strings.
An intentionally empty action is valid and keeps its normal labeled "used" report; it is not an
invalid-configuration fallback. Presentation hints include hidden/card-only controls, item-retention
and confirmation text for user-invoked rules, and hiding prose controls; they describe UI behavior, and
[Sheet UI surfaces](#sheet-ui-surfaces) lists the ones the sheet honors.

| Trigger | Meaning |
|---|---|
| `{type: "passive"}` | Collect declarations and reversible modifiers while the source is active; never spend, roll or perform an action on a render. |
| `{type: "action", timing?, visibility?}` | Explicit invocation. `timing` is `action` (default), `downtime` or `rest`; `visibility` is `sheet` (default), `chat` or `both`. Timing and presentation do not grant extra rest slots. |
| `{type: "roll", phase, on, activation, audience?, scope?, defaultOn?, repeatable?, group?, groupScope?}` | `phase` is `before` or `after`; `activation` is `automatic`, `optional` or before-roll `required`. `audience` defaults to `self`, with `ally` and `any` supported. `defaultOn` is only for optional before-roll choices. An after-roll control's chat card style and group is the rule's `presentation.chatButton`. `repeatable: true`, `group` (a label) and `groupScope` (`source`, the default, or `actor`; requires `group`) configure the per-roll claims of an after-roll rule ([Per-roll claims](#per-roll-claims-and-audiences)) and are rejected before a roll (code `trigger`). |
| `{type: "event", event}` | Core-owned notifications: `rest.started`, `rest.move`, `rest.completed`, `rest.ended`, `scene.ended`, `session.started`, `damage.before`, `damage.after`, `damage.dealt`, `hp.marked`, `action.used`, `attack.made`, `effect.applied`, `effect.expired`, `effect.removed`, `armor.cleared` ([armor clears](#armor-clears-ally-damage-offers-and-roll-records)), `rest.reported` ([rest report reroll](#cross-actor-rest-operations-casts-and-rerolls)) and `entities.summoned` (run by a
`summonEntities` step, see [Entities](#entities)). They configure extensions, not replacement core state transitions. |
| `{type: "event", event, activation?, defaultOn?}` | Optional/default activation is valid only for the choice events `damage.before` and the rest events (`rest.started`, `rest.move`, `rest.completed`, `rest.ended`; a rest choice is `optional` or `automatic`, never `required`). Other events are always automatic. |
| `{type: "watch", condition, edge, given?}` | Observes a typed boolean state condition on `enter` or `exit`; with `given`, the edge counts only while `given` holds on both the old and the new sheet state; it does not poll arbitrary expressions or replace core lifecycle events. The host applies host-applied watch rules on every normalized sheet change, the browser runs the others after each saved local change ([Reusable extensions](#watch-rules-effect-expiry-counter-maxima-and-pool-checks)). |

Roll `on` accepts `any`, `duality`, `trait`, `action`, `reaction`, `attack`, `damage`, `spellcast`,
`trait:<Trait>` or `source:<exact source tag>`. `action` excludes reactions and damage;
`duality` includes action/reaction Duality rolls, not plain/damage rolls. `trait` requires a trait.
Roll `scope` is `any` (default), `sourceWeapon`, `primaryWeapon`, `secondaryWeapon` or `anyWeapon`;
weapon scopes exclude unrelated spell-damage rolls. `sourceWeapon` means the originating weapon,
not whichever weapon is equipped first. Roll `weaponClassifiers` (optional, 1-16 distinct IDs) further requires the roll's own
weapon (the one `RollMeta.weapon` names, so never spell damage, a companion or a feature weapon) to carry at least one of them in
its `weapon.classifiers`, after a `weaponProfile` whose own `classifiers` replace the weapon's
([weapon classifiers](DAGGERHEART_DATA.md)); classifiers never imply each other. Charging Quiver uses `["arrows"]`. An after-roll rule has one claim per character/source/rule/roll, which the
host records and checks ([Per-roll claims](#per-roll-claims-and-audiences)); this does not bypass its configured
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
is still a declaration. Source absence does not itself prescribe deletion of saved state.

Catalog-level templates are shared by entries and nested sources in that document:
`{id, parameters: {name: ValueType}, steps, returns?: {type: ValueType, value}}`.
Parameters are required and exact; defaults and untyped extension bags are deliberately not supported.
A `call` supplies `{template, args, as?}`. Templates may call other templates, but cycles, including
calls hidden in branches or effect definitions, fail validation even when currently unreachable.
Shared use across categories means placing the same template definition in those catalogs;
there is no implicit cross-file template lookup or homebrew-pack loader. For reusable definitions
across files, a standalone library uses
`{format: "dmmap-daggerheart", version: 2, kind: "templates", templates: Template[]}`.
`loadTemplateLibrary(input, options?)` validates it; `options.templates` supplies other loaded
libraries. All libraries and a catalog's local templates share one ID namespace during validation.
Duplicate IDs, unknown calls and cycles across library boundaries fail. There is no implicit filesystem
lookup.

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
The default registry is empty; the conformance fixtures' signatures exercise reuse, not implemented handlers.
A handler implementation must enforce its mechanical/range constraints and execution budget.

## Triggers and steps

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
| `resource {reset?, loss?, group?, groupMax?, cardOnly?, while?, display?, emptiesOffLoadout?}` | Configure a reset period/value, long-rest loss, shared pool cap and presentation hint without inventing recharge behavior. Rests apply `reset` and `loss` as described under "Period resets" in [Persisted automation state](#persisted-automation-state). `while` (a shared pool only) holds the pool at 0 while it is false ([effect lifecycle](#effect-lifecycle)). `display` (also on `bindPool`) is the number the sheet shows instead of the stored value, read-only (see [read-only pool displays](#use-restores-claimed-pool-bindings-and-displayed-values)). `emptiesOffLoadout: true` (a shared pool only, code `resource`) keeps the pool on the card: the host empties it when no card in the holder's loadout declares it (the card is vaulted, or gone while another character's effect binds the pool) and a borrowed copy's `Copycat/<card>/<pool>` once the card is no longer borrowed; every effect bound to the emptied pool ends (`OffLoadoutPools`). |
| `counterMax {source, counter, max}` | While this source is active, the counter `counter` of the source whose usage key is `source` (`feat:`, `card:`, `weapon:`, `armor:` or `item:` and the name) allows at least `max` (a literal 1-1000000) uses. A host-read marker, directly in an unconditional passive rule (code `context`). See [Reusable extensions](#watch-rules-effect-expiry-counter-maxima-and-pool-checks). |
| `counter {id, max, per}` / `use {counter, deferred?}` | Declare and consume a shared use limit. A `deferred: true` use fails the run with `exhausted` when no use is left, which blocks the row like any use, but consumes nothing and emits no operation: a later rule of the source consumes it. `per` is `rest`, `shortRest`, `longRest`, `scene` or `session`. A long rest satisfies short-rest/rest limits; scene limits also reset on rests/new sessions; session limits only on new sessions. Reconnects reset nothing. Where each reset runs: [Persisted automation state](#persisted-automation-state), "Period resets". |
| `state {id, valueType, initial?, reset?, max?, optional?}` / `setState {state, value}` or `setState {state, clear: true}` | Declare a source-namespaced persisted value and assign values of its declared scalar, enum or bounded-array type. Saved in the source's `automationState` record (see [Persisted automation state](#persisted-automation-state)). An `optional: true` state (a `number`, `string` or `enum` state) may hold no value: `initial` is then optional, the state reads as an optional value of its type (`present`, `coalesce`), `setState` stores a plain value and `clear: true` (optional states only) removes the saved value. `initial` is required otherwise. A `boolean` or array state cannot be optional (JSON Schema). See [Effect groups and element choice](#effect-groups-and-element-choice). |
| `modify {stat, value}` | Passive additive stat modifier, including `trait.<Trait>`, all `traits`, `thresholds`, Evasion, Armor Score and Proficiency. |
| `grant {stat, amount, lifetime, record?}` | Capacity/stat grant. `lifetime: "source"` is passive and reversed on removal; `"permanent"` is an explicit non-passive grant. A permanent HP/Stress slot grant with a `record` (an effect handle of a `permanent` effect the run applied) is a host batch operation (see [Special card actions and permanent effects](#special-card-actions-and-permanent-effects)); without one it declares intent only and the host refuses it. |
| `borrowCard {prompt, maxLevel, as}` | The player picks a domain card of another active character's loadout of printed level 1 to `maxLevel` (1-12); binds `{name, level, from}` (the card, its level and its lender's name) to `as`. A top-level step of an action rule (code `context`). A host batch operation; see [Card borrowing](#card-borrowing). |
| `replaceAncestry {ancestry, feature}` | Replace the acting character's ancestry keeping one of its features (core-owned, a host batch operation); see [ancestry choice](#ancestry-choice). |
| `moveCard {operation, prompt?, permanent?, as?}` | Move a domain card between the loadout and the vault, or swap the source's own card with a vault card; see [Card vaulting](#card-vaulting). A host batch operation; binds the vaulted card as `{name, level, domain}`. |
| `startCountdown {name, start, values?}` | Start a GM countdown of the session at `start` (1-100), named by `name` formatted with `values` like a report (at most 100 characters; the host clips a longer formatted name and replaces control characters). A host batch operation. |
| `spend {resource, amount, preview?}` | Pay a nonnegative cost: mark HP/Stress/Armor; subtract Hope/custom points. Unpayable costs fail, never clamp to a partial payment. Optional `preview` is a nonnegative number or expression that roll-option row text shows instead of `amount` (availability checks, combined-cost blocking and payment always use `amount`). Only a top-level spend of a before-roll rule honors it, so validation rejects it anywhere else (diagnostic code `preview`); a negative preview value shows as 0. A roll option's rule is cut before its first top-level `table` step: the steps before it (roll changes, costs, uses) stage, fold into the roll and commit (after the send) or join like any option; the steps from the table onward are dry-run for their roll changes only (nothing shown, chained or committed), then run again after a successful send from the then-current state, seeing the literal results the first part bound, and commit with no report after the option stage, or join the requesting workflow while it still waits for its roll (a requested roll's or damage action's run, which then commits them with its own operations). So a before-roll rule's first `table` step must be a top-level step: a table nested in a `branch` or `forEach` before it is rejected (validation code `context`). The roll dialog replays the first faces each part drew on every re-stage and in the post-send run, so a retried send or a retried declined commit never produces a new outcome. The part after the table may ask for nothing beyond the option's inline controls. |
| `change {resource, operation, amount, target?, as?}` | `gain` adds Hope/custom points; `clear` reduces marks/Hope/custom points; `mark` marks HP/Stress/Armor or subtracts custom points; `set` assigns a bounded value. `"all"` is only for clear/mark. Respect track caps, HP healing floors and core state rules. `as` returns the actual nonnegative amount changed, not the requested amount. An explicit actor target requires an explicit core track, not an ambiguous local pool. |
| `consumeItem {amount}` | Consume whole units of the inventory source after a successful invocation; invalid on non-inventory/effect sources. A weapon source counts as one unit: using it up removes the weapon from its weapon list (`BatchResourceOps.consumeItem`). |
| `gainItem {item}` | Add one unit of the consumable or item catalog entry named `item` (its name, looked up in consumables, then items) to the acting character's inventory, stacking onto a row of the same entry within its carry cap (5 for a consumable); a full stack refuses the run. Only in an action rule (code `context`); a rest move adds items through its `restConfig` instead. A host batch operation: the host accepts only the item the stored action rule names and adds it from its own catalog (`AutomationBatchEndpoint.applyGainedItem`). |
| `roll {dice, label?, as}` | Roll the explicit pool, returning a `roll` handle. `dice` is `{count, sides, bonus?}`; no random expression functions or implicit Proficiency multiplication. |
| `outgoingDamage {proficiency?, damageDie?, multiplier?, magic?, maximizeDie?, combo?, matchingDice?, linkedDamage?}` | Directly in a before-roll rule, at most one per rule. Every setting but `linkedDamage` is a constant (`linkedDamage` is a number value evaluated when the option is staged, so it can read the option's quantity and the actor's traits). On a damage roll the roll owner adds `proficiency` Proficiency dice, doubles the damage total and every contribution when `multiplier` is 2 (a host without roll multipliers blocks the roll), labels and tags the damage `magic`, and with `maximizeDie` shows a Damage die control on the option row (the dice of the damage expression being built) and replaces the chosen die by its maximum before sending. On any other roll (an attack) it carries the summed `proficiency` and the largest `damageDie` as the `proficiency:N` and `damageDie:N` source tags that the chat card hands to the damage dialog; `damageDie` and `magic` do nothing on a damage roll or an attack respectively. `combo: true` makes a weapon damage roll carry the Combo die (`damageRules.comboDie`), requires a host that rolls Combo Strike, and allows only one Combo option to be selected across the roll's options; it does nothing on other rolls. `matchingDice: true` makes a weapon damage roll carry `damageRules.matchingDice` (the host doubles the matching dice; a host without Sacred Resonance blocks the roll) and does nothing on other rolls. `linkedDamage` is carried by an attack or any other duality roll as the `linkedDamage:N` source tag (the sum over the selected options; the tag is present whenever an option has the setting, even for 0), which its chat card hands to the damage dialog; it does nothing on a damage roll. `critical: true` (requires `proficiency`) makes the Proficiency apply only while the damage roll is a critical hit: the damage dialog counts it while its Critical damage box is checked (opened from a critical attack, or ticked by hand), and an attack does not carry it. `minimumProficiency: 0` makes a damage roll scale by the unfloored Proficiency (base plus modifiers, never below 0; `unflooredProficiency`) instead of the sheet's floor of 1 while the option is selected (for example Deathrun's Proficiency floor). `rerollBelow` is a number value evaluated when the option is staged, like `linkedDamage`: a weapon damage roll carries the largest value over the selected options as `damageRules.rerollBelow`, and the host rerolls every damage die below it once while it rolls ([Dice selection](#dice-selection-dice-of-a-pool-and-damage-rerolls)). |
| `rollModifier {value?, dice?, diceResource?}` | Add a flat/dice contribution. Before-roll selection computes contributions against the pre-payment roll snapshot; combined costs/uses are checked before submission. `diceResource` (a pool ID, only before a roll and with `dice`) marks the contribution's dice as dice of that pool ([Dice selection](#dice-selection-dice-of-a-pool-and-damage-rerolls)). `dice` is `{count, sides, bonus?, subtract?}`: `subtract: true` (only in a before-roll rule, validation code `context` elsewhere; the constant `true`, and only on a `rollModifier`'s dice) subtracts the dice from the roll, a penalty die such as `-1d6` ([Subtracted dice](#subtracted-dice)). |
| `require {when, unavailable}` | Fails the run with diagnostic code `unavailable` and the message `unavailable` (`{source}` is replaced by the source's display name) when the boolean `when` is false. The sheet's pre-click and pre-selection dry runs report that message as the rule's blocker, so a row is shown disabled with it (a roll option row is a disabled, unticked checkbox with the message beneath; an after-roll trigger is a disabled button titled with it). `require` steps at the very start of a rule are the row's availability checks: the sheet reads them first, in order, before an exhausted use or an unpayable cost. A `require` after any other step is checked only when the run reaches it, after those. Not allowed in passive rules. |
| `requestChatRoll {label, count, sides?, keep?, base?, minimumCount?, unavailable?, damage?, bonus?, spent?, spentOne?}` | Post a plain roll to the chat through the roll owner (`Interactions.requestChatRoll`): `count` dice of `sides` (the highest `keep` kept) after an optional named `base` value, sourced like the rule. The host rolls it, so the run never learns the result and the step has no `as`. `count` below `minimumCount` fails the run with `unavailable` when the step is reached, before the roll owner is asked; the sheet's pre-click availability dry run reports that message unless an earlier `requestAmount` stops it. A declined or unsent roll fails the run before its later steps and spends are applied; the step reads the sheet before the rule's spends. On the sheet the roll is posted when the run completes, right before its commit and never after a host round trip: a run that is cancelled or fails before then posts nothing, a post that fails commits nothing, and a commit the host rejects afterwards leaves the posted roll unpaid with a notice (see "Commit prefix"). Not allowed in before-roll rules. `spent` makes the roll a resource roll: the roll owner posts `count` dice of `sides` (plus the flat `bonus` after them) with a single breakdown line `<count> <spent>`, tagged with the source's key; `spentOne` (a nonblank label that requires `spent`) is the singular the line uses for a count of exactly 1 ("1 handful of gold", "2 handfuls of gold"; without it the line always uses `spent`); `spent` requires `sides` and excludes `keep` and `base`; `damage` and `bonus` (a whole number, never negative) require `spent`. With `damage` (`magic` or `physical`) it is a damage roll instead (damage label and `damage,magicdamage[,spelldamage]` or `damage,physicaldamage` tags, `spelldamage` for a domain card source) and carries no source key. `damage` without `spent` is a feature damage roll the host rolls at once: `count` dice of `sides` plus the flat `bonus` (requires `sides`, excludes `keep` and `base`), labelled with `label` and tagged `damage` (plus `magicdamage` for magic). `consequence` (at most 1000 characters, `{result}` is its only placeholder) is the line shown on a feature roll's card under the source's name: the roll request carries it and the host shows it as the roll's `featureRoll` with `{result}` replaced by the total it rolled (an older host ignores it). `action` also tags the roll `featureAction:<source legacy key>:<action>`, so roll triggers that select that tag react to it. A run that posted a chat roll and has no report line of its own (no cost, change or `report` line) posts no action report: the chat roll is its record. |
| `requestDamage {dice, damageType?, fixed?, extraDice?, spellcastCount?}` | Open the roll owner's damage dialog for a damage roll of the source (`Interactions.requestDamage`), as the sheet's own damage action does: `dice` is `{count, sides, bonus?}` with literal numbers, `damageType` is `physical` (the default) or `magic`, `fixed` keeps the dice from being scaled by Proficiency, `extraDice` adds that many dice to the pool and `spellcastCount` multiplies the dice count by the Spellcast trait total (no dice without a Spellcast trait). The dialog is titled and sourced like the rule's source row and enforces the cost and blocker of the rule while it is open: the roll is blocked when the rule can no longer run or its cost, added to the selected roll options' costs, cannot be paid. The owner rolls and posts the damage, so the run never learns the result and the step has no `as`; nothing is revealed before the send. Closing the dialog unsent cancels the run before any spend. When the player sends, the dialog sends the roll first; once it was sent and the dialog's v2 options joined through `NestedRuns`, the run finishes and commits in the background. A send that fails keeps the dialog open for a retry and commits nothing; a commit the host rejects after the send leaves the roll in chat, unpaid, with a notice. The step is folded out of the host batch like `requestChatRoll`, and the sheet logs no action report for a run that contains it (the chat roll is the record). Not available in a before-roll rule. Further settings: `critical` (boolean value) opens the dialog as a critical hit; `spell: true` makes it a spell's damage (magic unless `damageType` says otherwise, tagged `spelldamage`, titled by the rule's label); and the weapon form `{weapon: "event", halfProficiency?: true}`, only in an after-roll rule and without `dice` or the dice settings, opens the damage dialog of the equipped weapon of the roll the rule reacts to (its Fear die initializes options that read the attack's Fear; `halfProficiency` halves the Proficiency dice, rounded up, for example Glancing Blow), which the owner sends as an ordinary damage roll to the attack's chat recipient (a whispered attack's damage stays whispered). In an after-roll rule the dialog enforces the rule's cost and blocker against the posted roll, the roll is sent first and the run (with its per-roll claims) commits after the send; chat rolls of an after-roll rule are posted when the run completes, right before its commit. A sheet action whose `requestDamage` is the weapon of an attack (`requestRoll.weapon`) is run by that attack's chat Damage button with the attack's critical and Fear die. |
| `experienceCost {resource: "stress", multiplier}` | Replace the cost and multiplier of a selected Experience, directly in a before-roll rule. Multiple replacements or a missing Experience block the roll. |
| `experienceRefund {dice, diceText, min}` | Declare a passive Experience refund; its literal dice text must describe the same pool. The first active feature/heritage declaration rolls only when an Experience is used and reports its payment or refund. |
| `rollTrait {trait}` | Before-roll rules only. The roll uses the named trait (`trait` is a trait name or a string expression that evaluates to one; any other value fails the run) instead of the trait it names: the roll dialog replaces the trait contribution and recomputes the roll bonus with the new `trait:<name>` tag, so passive and effect modifiers keyed to the trait follow it. The posted roll keeps its original tags. When several selected options set a trait, the first in source order wins. Staged runs fold it without committing it. |
| `rollOutcome {outcome}` | Change a noncritical Duality outcome to Hope/Fear, not dice, total or automatic Hope rewards. Critical resolution stays core-owned. |
| `changeFear {operation, amount}` | Gain, clear or set Fear through the core-owned Fear track. |
| `chatRoll`, `table`, `requestRoll`, `requestAmount`, `rollDifficulty` | Represent plain chat rolls, bounded inclusive outcome tables, requested Duality/action rolls, bounded numeric input and a before-roll difficulty adjustment. `requestRoll.weapon` names an action rule of the same source with a top-level `requestDamage` of literal dice (validation codes `reference`, and `context` in a template; `weaponEffect` names an action rule of an effect the rule applies instead, see [Chat follow-ups](#chat-follow-ups-extra-duality-dice-and-option-dice)): the requested roll carries that damage as its feature weapon, named after the source, so the roll's bonuses see the weapon and its chat card offers the Damage button. The roll is also tagged `v2weapon:<source instance key>:<rule>`, and the button runs exactly that rule; a roll without the tag is resolved by the weapon's name. |
| `dualityDice {operation, ...}` | Configure advantage/disadvantage, die replacement/addition, flat bonuses, swaps and rerolls without feature-specific flags. Context rules distinguish before-roll edits ([Before-roll Duality dice](#before-roll-duality-dice)) from after-roll edits. After a roll, `swap`, `bonus {die, value}` and `reroll {die: hope|fear|duality}` change the posted roll (host-applied) and `repeat {die: duality|hope, withAdvantage?, withDisadvantage?}` posts it again as a new roll; the two `with` flags apply only to a `duality` repeat and exclude each other. See [Posted-roll changes](#posted-roll-changes). |
| `damageRoll`, `damageRules`, `adjustDamage` | Describe damage rolls, passive weapon damage rules and incoming-damage adjustment operations. Resolution and severity application remain code-owned. `adjustDamage {operation, amount?, resource?}` and the stage condition `damageGate {gate, severity?, amount?}` are allowed only in a `damage.before` rule (code `context`); see [Incoming damage and mitigation](#incoming-damage-and-mitigation). So are the mitigation dice `damageDice {dice, success?, each?, as?}` (`each` requires `success`, code `value`), see [Stored rolls and effect-coupled mitigation](#stored-rolls-and-effect-coupled-mitigation). |
| `weaponProfile`, `weaponRestriction`, `reloading`, `attach` | Describe alternate weapon profiles, trait bounds, reload rules and attachment payloads as generic data. |
| `tokenLight {preset: "torch", rangeTiles?, color?, brightness?, flicker?, flickerSpeed?, castsShadows?, revealMode?, ownerOnly?}` / `tokenMovement {blocked?, phase?}` / `tokenAppearance {sizeMultiplier}` | Host-read markers, directly in an unconditional passive rule (validation code `context`); the JSON Schema bounds the settings. The host reads them from the stored copy through `SourceAutomation`. `ActorEquipmentLights` gives each of the actor's tokens one character light: the first `tokenLight` of each `activeWeapons` row and every `tokenLight` of a stored effect (`ActorEffectMarkers`) are candidates, and the one with the largest `rangeTiles` (the preset's range when unset) wins, the earlier on a tie (weapons before effects, in sheet order). `MoveValidator` refuses the holder's player moves while a stored effect has a `tokenMovement {blocked: true}` step, and lets them pass through walls and closed doors (not off the map) while one has `tokenMovement {phase: true}`, as the host-written Spectral Form does; at least one of the two is required. `tokenAppearance` is read from stored effects only: the product of their `sizeMultiplier` values (each and the product 0.25-4) scales the token (`TokenInstance.sizeMultiplier`, drawn and hit-tested at `effectiveSizeTiles()`; the DM's own `sizeTiles` is kept). An invalid weapon light is reported as invalid light settings; an invalid effect marker is logged and ignored. Further host-read movement flags extend `tokenMovement` instead of adding steps. |
| `generatedWeapon {name, slot, range, damage, damageType, hands, tier, trait, steps?}` | A weapon the source grants: while the character has no other active weapon it is the only active weapon (the sheet row is marked `generated: "brawler"`, the saved value that marks any source-granted weapon), and it is removed once another weapon is equipped. It replaces the default unarmed attack every character otherwise has while no weapon is active (a two-handed Melee row marked `generated: "unarmed"`, d4 physical damage, Strength or Finesse as saved in the sheet's `unarmedTrait`, else the higher of the two; its name and feature are the shared texts `sheet.equip.unarmed*`). The first active source in sheet order that grants one wins. Only a top-level step of an unconditional passive rule, at most one per source (validation codes `context`, `duplicate`). `damage` is weapon damage text such as `d8+d6` (every die scales with Proficiency, as any weapon's). `trait` is a fixed trait, or `{state}` naming a declared `string` state, or an enum state of trait names, of the same source that holds the player's choice: the weapon row offers a trait select (`<name> trait`) that commits a silent `setState` of that state through the v2 commit path; while the state holds no saved trait the weapon keeps the trait it was generated with before, else takes the highest trait total (the first in trait order wins a tie). `steps` (1-16 `modify` steps only) are the weapon's own modifiers: they apply while it is the character's only active weapon (`RuntimeContext.generatedWeapon`, and on the host `PassiveStatFold`), never otherwise. |
| `rollReward {hope?, stress?}` | A bonus on the roll's one reward claim (the Hope, and on a critical the Stress, the roller claims from a successful roll with Hope); each amount is a whole number from 1 to 100. Only in a roll reward rule (`isRollRewardRule`): an automatic after-roll rule for the roller's own roll (audience `self`, no `repeatable`, `group`, `groupScope` or `section`, no label, description, texts or presentation) whose steps are all `rollReward` (validation code `context`). Such a rule is never shown or run as a trigger: when the roll's reward button is painted, the roller's sheet adds the amounts of every reward rule whose trigger (`on`, `scope`) matches the posted roll and whose condition holds (`rollRewardBonus`), shows them on the button and names the rules in the claim (`/api/roll-reward` `bonuses: [{source, rule}]`). A rule whose condition cannot be evaluated adds nothing; the player is told once per source and session, not on every repaint. The host reads each named rule of the roller's sheet through the [host automation accessor](#host-automation-accessor), requires it to be a roll reward rule and adds its literal amounts (Stress only on a critical); the client decides which rules apply, as for posted-roll changes. A named rule the host cannot resolve rejects the claim (400). `instead: true` (no amounts) instead makes an alternative reward rule that closes the claim, see [Hope reward alternatives](#hope-reward-alternatives). |
| `restConfig`, `deathMove` | Configure supported rest slots/moves and death-move choices; lifecycle and resolution remain code-owned. `restConfig` is also the declaration of a rest choice or downtime action ([Rest and downtime actions](#rest-and-downtime-actions)). `deathMove {kind}` declares a death-move option and `deathMove {move}` is a death-move action ([Death moves](#death-moves)). |
| `repostRoll {where, count, prompt, label?, consequence?, unavailable?, as?}` | After-roll rules only (their own steps, not a template). The player picks `count` (1-100) of the event roll's kept dice that `where` (with `die` in scope) selects, and the host posts the roll again as a new roll without them; at least one selected die must remain. See [Multi-target dice](#multi-target-dice). |
| `editDice {roll, operation, where, value?, as?, anyPool?}` | Select from the finite referenced roll pool using a boolean `where` predicate with `die` in scope. `reroll`, `double`, `set` or `remove` edits only selected dice; only `set` takes `value`. Preserve unaffected dice and provenance. This is the declarative surface for dice-pool/reroll predicates, not a feature-specific handler. An edit of `event.roll` after a roll is applied by the host and binds no `as` ([Posted-roll changes](#posted-roll-changes)). `anyPool: true` lets a posted-roll edit select Combo Strike and subtracted dice too ([Dice selection](#dice-selection-dice-of-a-pool-and-damage-rerolls)). |
| `selectDice {prompt, roll, where?, min, max, maxLimit?, as}` | A dice picker over the dice of `roll` for which `where` holds (`die` in scope; every die without it). Binds the picked positions in `roll.dice` (`die.index`), ascending, as a number array of at most `max`. See [Dice selection](#dice-selection-dice-of-a-pool-and-damage-rerolls). |
| `choose {prompt, options, min, max, as}` | Select distinct IDs from explicit `{id, label, condition?}` options. Returns a bounded string array; labels never determine availability. |
| `choose.optionsFrom` / `selectEntities` | Derive bounded choices from catalog data or a declared entity collection; validate IDs, labels, filters and entity kind. |
| `selectTargets {prompt, from, includeSelf, min, max, filter?, as}` | Select a bounded actor array from `connectedParty` or `allActors` (including offline saved actors). Optional `filter` sees `candidate`; `includeSelf` is explicit. |
| `let {value, as}` | Bind a typed value at this step, including snapshots needed before later spending/changing a pool. |
| `branch {condition, then, else?}` | Execute exactly one ordered branch; omitted `else` is empty. Both branches are validated. |
| `forEach {collection, item, index?, maxIterations, steps, collect?, as?}` | Iterate a finite typed collection. Optional `index` also binds the item's zero-based position as `locals.<index>` (a number; a name other than the item's). Optional `collect` plus `as` returns a bounded array from body scope; both are required together. If the collection exceeds its cap, fail rather than truncate. There is no `while`, recursive call or unbounded repeat. |
| `call` / `handler` | Invoke the validated template/signature above. `as` is invalid when no output is declared. |
| `applyEffect {effect, target?, as?}` / `removeEffect {key, target?}` / `removeEffect {self: true}` | Apply/remove typed effects subject to core ownership/protection. `removeEffect {self: true}` (without `key`, `target` or `fromSource`) ends the running effect instance itself, not every effect of its key; only an effect's own rules can run it (any other source fails with code `context`). An effect with `bindings` fills `{name}` placeholders of its text ([Effect tags and weapon expressions](#effect-tags-and-weapon-expressions)), its name and its own rules' labels and descriptions as it is applied (each placeholder must name a scalar binding, code `text`). An effect is `{key, name, kind, duration, stacking, text?, bindings?, ends?, while?, onlineCondition?, automation?}`. Each end condition has a lifecycle `event`, optional boolean `when`, optional `count`, optional `actor: "holder"|"source"` and optional `unlessOption`; the [effect lifecycle](#effect-lifecycle) runs them and `while`. `kind` is `buff`/`debuff`; `duration` uses the existing manual/rest/scene/session meanings. `stacking` is `stack`, `replaceSource`, or actor-wide `replaceKey`. Keys and display names are separate. An optional `group` (an ID) first replaces the holder's other effects of that group, whatever their key or source ([Effect groups and element choice](#effect-groups-and-element-choice)). An optional `linked {to: "party", effect}` gives the party a copy of `effect` while the holder carries this one ([Linked grants and source ends](#linked-grants-and-source-ends)). |
| `createEntity`, `selectEntities`, `updateEntity`, `removeEntity`, `setMode`, `clearMode` | Describe bounded source-owned entities and mutually exclusive named modes; entity stats are declared and validated per source. They persist in the source's `entities`/`modes` (see [Persisted automation state](#persisted-automation-state)); the sheet shows them on the source row and reports their changes ([Entities](#entities)). |
| `companion {evasion, stress, maxStress, damage, range, dice, ranges, options}` / `companionTraining {count}` / `companionIntercept {armored?}` | The companion declaration and extra training picks the code-owned companion lifecycle reads (directly in an unconditional passive rule, one each per source), and the mitigation declaration of the companion taking the hit (`damage.before` only). See [Companion lifecycle](#companion-lifecycle). |
| `entityPool {resource, name}` / `summonEntities {count, unavailable?}` | Counted entities in a resource pool, and the action step that adds them to the active sources' entity pools within their limits, running each pool's source's `entities.summoned` rules. See [Entities](#entities). |
| `helpAlly {die, spellcastOnly?}` / `helpDie {die}` / `helpExperiences` / `helpEvasion {amount, counter}` | A way to Help an Ally (directly in an action rule, run from the core Help an Ally dialog, which names the ally), and the helper's passive help die, Experiences and Evasion markers. See [Help an Ally](#help-an-ally). |
| `tagTeamBonus {extraUses?, partnerHope?}` / `tagTeamWay {hope, partners, counter, sessionLimit?, pair?}` | Host-read Tag Team Roll markers (directly in an unconditional passive rule): more Tag Team Rolls per session or a lower Hope cost for allies, and another way to start a Tag Team Roll. See [Tag Team](#tag-team). |
| `report {text, values?}` | Format explicit scalar substitutions using the existing brace escaping. A value may also be a bounded array of scalars, which is listed as its items joined by ", " (for example the faces of a roll collected with `forEach`). Missing substitutions fail; report text never executes mechanics. |

`resource` references are `{track: "hp"|"stress"|"hope"|"armor"|"scars"|"permanentHp"|"gold"|"companionStress"}` (`companionStress` is the companion's Stress), `{resource: "<local ID>"}` (a declared resource or a pool binding),
or an expression returning a typed resource handle. Actor targets are expressions returning actor handles.
Primitive calculations use the staged local state in order, except the documented pre-payment roll
snapshot. Cancellation or rejection must not leak staged costs, uses, inventory or effects. The
runtime stages a single rule run (see [Runtime](#runtime)); the [host batch transactions](#host-batch-transactions) define the
host commit boundary.

### Roll pipeline

Where roll rules run around one Duality roll a sheet sends. Nothing host-bound comes before the dice: before-roll options
fold into the roll locally and commit after the send; after-roll rules run against the posted roll and the host applies
their changes to it. The details are in the sections named in the boxes and in [Sheet UI surfaces](#sheet-ui-surfaces).

```mermaid
flowchart TD
  OP["Roll dialog opens: matching before-roll rules become option rows; passive roll modifiers fold into the roll bonus"]
  OP --> SL["Player selects options: each selected rule is staged in order on chained state; modifiers read RuntimeContext.rollSnapshot"]
  SL --> FO["foldBeforeRoll: rollModifier, rollDifficulty and dualityDice fold into the outgoing roll - Before-roll Duality dice"]
  FO --> SE{"Send the roll to chat"}
  SE -- "send fails" --> RT["Nothing commits; the dialog stays open and a retry replays the same dice"]
  SE -- "plain roll" --> CM["The option stage commits as one host batch, CommitRequest.rollSent"]
  SE -- "requested roll" --> NR["Options join the requesting run through NestedRuns; RollGate.posted commits the run's prefix"]
  CM --> CC["Chat card of the posted roll"]
  NR --> CC
  CC --> AU["Automatic after-roll rules: run once per sent roll after its commits settled, one commit request"]
  CC --> BT["Optional after-roll rules: buttons on the card by audience and section"]
  BT -- "click" --> CL["The run takes its per-roll claims on this sheet"]
  CL --> PC["Posted-roll operations stay in the run result with the roll reference"]
  AU --> PC
  PC --> HB["Host batch: stale check of rolls and total, claimRoll records featureUses, PostedRollEdits rolls new faces - Posted-roll changes"]
  HB -- "applied" --> UP["broadcastRollUpdate: every client sees the changed roll and its claims"]
  HB -- "409: claimed or changed" --> RJ["Nothing changes; the claims on the sheet are released"]
```

A `dualityDice` `repeat` after a roll is not a change of the posted roll: the roll owner posts a new roll before the run
commits ([Posted-roll changes](#posted-roll-changes)).

### Before-roll Duality dice

A before-roll rule (a roll option, or a passive roll rule) changes the Duality dice of the roll it joins with these
`dualityDice` operations (`BEFORE_ROLL_DICE` in `automation/step-sets.ts`). The roll dialog folds them
(`foldBeforeRoll` in `daggerheart/automation/surfaces.ts`); on a roll that is not a Duality roll they do nothing.

| Operation | Fields | Effect |
|---|---|---|
| `advantage`, `disadvantage` | none | Suggest advantage or disadvantage. The dialog's advantage control stays authoritative: each step votes +1 or -1 and the balance preselects it. |
| `ignoreDisadvantage` | none | A disadvantage selected in the dialog is not rolled; the roll breakdown names the sources that ignored it. |
| `advantageDie`, `disadvantageDie` | `size` | The size of the advantage or disadvantage die (default d6). Sizes are those of an advantage die (4, 6, 8, 10, 12, 20, 100); with several sources the largest wins. |
| `replaceDie` | `die` (`hope` or `fear`), `size` | Roll that Duality die with `size` sides: 12 (no change) or 20. Another size blocks the roll with a "cannot apply" message. |
| `helperDie` | `size` | A helper's advantage die (see [Help an Ally](#help-an-ally)). |

The validator requires `size` for `advantageDie`, `disadvantageDie`, `replaceDie` and `helperDie`, `die` for `replaceDie`,
and rejects `die: "duality"` for them (code `value`). The after-roll operations are under [Posted-roll changes](#posted-roll-changes).

### Posted-roll changes

An after-roll rule may change the roll that triggered it, which is already in chat. The browser runs the rule and
chooses the change; the host applies it to its stored roll message, persists it with the batch and broadcasts the
updated roll. Only the host changes a roll in chat, so these changes are host-applied, but they stay inside the roll
trust boundary above: the client still decides which rule applies (its conditions read `event.roll` in the browser),
and the host rolls any new faces itself rather than accepting faces from the client.

Posted-roll operations are the after-roll operations that `isPostedRollChange` (`surfaces.ts`) selects:

| Operation | Host change (`PostedRollEdits.java`) |
|---|---|
| `rollModifier {value?, dice?}` | Adds the value, and rolls and adds the dice, as one new breakdown entry each (labelled with the batch label). |
| `rollOutcome {outcome}` | Sets a noncritical Duality outcome. |
| `dualityDice {operation: "swap"}` | Swaps different Hope and Fear dice; the total is unchanged and the outcome follows the dice. |
| `dualityDice {operation: "bonus", die, value}` | Adds a whole `value` from 1 to 100 to that die, the total and the expression, with a note; the outcome follows the dice. |
| `dualityDice {operation: "reroll", die}` | Rerolls the Hope die, the Fear die or both (`duality`); the total and outcome follow. |
| `dualityDice {operation: "extraDie", die}` | Rolls an extra Hope or Fear die (the size of that Duality die, no `size`) and keeps the higher of it and the rolled die; the total and outcome follow (`PostedRollEdits.extraDualityDie`). |
| `editDice` of `event.roll` | Rerolls, doubles (exactly one die) or sets (`values`) the selected dice; `remove` is not available for a posted roll. Combo Strike dice (`pool: "combo"`) and subtracted dice such as a disadvantage die (`pool: "subtracted"`) cannot be selected unless the operation carries `anyPool: true` (see [Dice selection, dice of a pool and damage rerolls](#dice-selection-dice-of-a-pool-and-damage-rerolls)), which only a step with `anyPool` authorizes (and the reverse). |

`dualityDice {operation: "repeat", die: "duality" | "hope", withAdvantage?, withDisadvantage?}` is not a change of the
posted roll: once the run is committed, the roll owner posts the roll again as a new roll tagged `reroll`, or a new
Hope die alone, exactly as the chat card sends a trigger's `reroll` (`rerollRequestFor` in `rollbuttons.ts`). The
advantage die is the largest of the roll's selected options (identified by their `option:` tag), the disadvantage die
that of the sheet's effects (automatic, unconditional before-roll rules); both default to d6.
`commitRun` folds it out of `result.operations`; `buildBatch` rejects it. If it cannot be sent, the sheet shows
"Not connected. The reroll was not sent." after the commit.

The runtime never learns the new faces of a posted-roll change. An `editDice` of the event roll emits
`{type: "editDice", source, from: "event-roll", operation, dice, values?}` with the indexes of the selected
`event.roll.dice` entries and fails when it binds `as` (code `unsupported`); it still cannot select the Hope or Fear
die, which only `dualityDice` changes, nor a `combo` or `subtracted` die, and `double` must select exactly one die. The
validator rejects `rollModifier`, `rollOutcome` and posted-roll `dualityDice` steps inside a template called from an
after-roll rule, and an `editDice` there whose roll comes from the template's `params` (which may be the event roll)
(code `context`), because the host authorizes only a rule's own steps; the runtime also fails an edit of the event roll
inside a template. An edit of a damage roll a feature doubled grows the dice-less doubling entry by the change
and the total by twice it (`PostedRollEdits.doubleIntoDoublingEntry`). Stored rolls identify that entry only by its
label (Smite, Invoke Torment, First Strike), so the shared check matches those labels. An after-roll `swap`, `bonus` or
`reroll` fails the run on a roll without Duality dice, and an after-roll `bonus` must evaluate to a whole number from 1
to 100.

**Kept and dropped dice.** `RollDetail` does not declare kept or dropped status. Both sides derive it from each
breakdown entry's expression (its keep-highest or keep-lowest term) and the current faces: the browser's
`event.roll.dice[].kept` when it reconstructs the roll, and the host when it recomputes an edited entry's total
(`DiceRoller.totalFor`, as damage dice edits do). The one stored exception is Help Ally's pool of single advantage
dice: the host keeps only the highest (`HelpAllyRules.refreshPool`), stores the other entries' indexes in an extra
`dropped` field and zeroes their totals. The browser reads that `dropped` field as not kept, and the host runs
`refreshPool` again after every dice edit. So:

- predicates and conditions see every face, kept and dropped (`event.roll.dice`, and `event.roll.faces`, every face of
  the message's `rolls` in order, including faces no expression term accounts for);
- a dropped die can be selected and edited; the total changes only if it is kept after the edit;
- an edit can change which dice of an entry are kept (rerolling the kept die of `2d20kh1` low can make the other one
  kept), because keep status is recomputed from the new faces, never carried over;
- an entry's non-dice adjustments are kept: its total changes by the difference of its formula totals.

**Wire.** The [batch request](#host-batch-transactions) has an optional `roll: {id, ts, rolls, total}`: the posted
roll (its chat message `id` and `ts`) with the faces and total the run read. It is required exactly when the operations
contain a posted-roll change.
`CommitRun.roll` carries it, plus `dice`, the position of each `event.roll.dice` entry among the message's faces,
which `buildBatch` uses to turn `editDice` indexes into face positions (the `roll` it sends has no `dice`). The host:

- finds the roll among this session's rolls and requires it to be visible to the acting character's player and made by an
  active character (the rule's audience is checked against the roller, see
  [Per-roll claims and audiences](#per-roll-claims-and-audiences) below), and checks once, before applying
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
  posted-roll operation must come from the workflow source. A batch of several rule runs (its `runs`, for example the
  automatic triggers of one roll) is checked per run instead: each run's posted-roll operations must come from that run's
  source and be authorized by its rule, read the same way and once per batch. Step allowances are counted per source and
  rule across the whole batch, so repeating a rule in several runs does not renew them. The host's report lines about the
  roll follow the report of the run that made them (the sheet sends one report per run, in order). Each step authorizes only as many operations per batch as one
  run can produce: one for a step outside any `forEach`, and inside a loop its `maxIterations` (multiplied through nested
  loops), where a loop over `event.roll.dice` or `event.roll.faces` runs at most once per die of the posted roll.
  Collections are expressions without array literals, so no other size is known statically. Two things stay outside this
  check: conditions and branches are evaluated by the client (a step in a branch the run did not take still authorizes its
  one operation), under the roll trust boundary. Repeating a rule on the same roll in separate batches is stopped by the
  host's per-roll claims, and the trigger's `scope` is checked against the roll's identity (both in
  [Per-roll claims and audiences](#per-roll-claims-and-audiences), below);
- applies the operations in order to a copy, adds their report lines to the action message, and persists the edited
  roll in the same store transaction as the sheets (with the Fear update when there is one). A rejected batch changes
  neither the roll nor any sheet.

This is additive: an older host rejects the request field or the operation types with an error naming them, and no
existing message changes, so `OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION` are unchanged. Posted-roll
operations are not listed in the message's `automationRolls`. `damageRules`, `rollDifficulty` and `adjustDamage` after a
roll stay blocked by `postedRollChange`; the validator rejects all three there. `RollData.faces` (optional, every
face of the message) is accepted in roll data sent to the host as well.

### Per-roll claims and audiences

**Claims.** Every after-roll run names its roll: `commitRun` attaches the roll to every after-roll run, `needsCommit` treats such
a run as needing a commit even without operations, `buildBatch` sends the batch's `roll` for it, and `commitBatch` posts a batch
with a `roll` even when its operation list is empty. The host (`AutomationBatch.claimRoll`), after the stale check and before any
operation, records the rule's claims on the stored roll message in its `featureUses` list:

- `<actor>:v2:<source>:<rule>` unless the trigger is `repeatable`;
- `<actor>:v2:<source>:group:<group>` for a `group`, or `<actor>:v2:group:<group>` with `groupScope: "actor"`, a group shared
  by every source of the character.

A claim that is already present rejects the batch with 409 ("This feature was already used on that roll." or "Another choice from
this feature was already used on that roll.") and changes nothing. The claims persist with the roll in the same
store transaction as the sheets and reach every client in the roll update (`rollUpdate.featureUses`, an existing field) and in
history after a reconnect; a duplicate delivery of a batch is stale or claimed. v2 claims never collide with
`<actor>:<legacy key>:<id>` entries. The sheet hides a rule whose claims the roll's `featureUses` (or this client, before the
roll update arrives) holds, keeps a `repeatable` rule's button after it was applied, and runs at most one automatic rule of a
claim group per roll. The host claims every run of the batch (its `runs`) whose rule is an after-roll rule of that run's own
(host-resolved v2) source, with that source's rules, audience and scope, all into the roll's one `featureUses` list: two runs of one
batch that share a claim or claim group reject it, and a run that is not an after-roll rule (for example the workflow run of a
batch that requested a roll) claims nothing. A batch with such a run must name its roll (400 "An after-roll rule must name the roll
in chat it reacts to."), so its operations cannot be repeated unclaimed. Trust gap: the host does
not tie actor-only operations (`spend`, `change`, `report` and so on) to the steps of the named rule, so a batch naming any rule
that is not an after-roll rule (or a source the host does not resolve as v2) can carry them.

**Scope.** The host derives the roll's identity from the roller's stored sheet when the roll is posted (`RollIdentity.derive`,
mirroring `sheetRollEvent` and `postedRoll`) and stores it on the message as `rollIdentity: {weapon?: {name, range, damageType,
own, slot?, source?, classifiers?}, spellCard?: {id, domain}}`: the effect replacement weapon or the active weapon of that name (after a
`weaponProfile:` alternate of its stored `alternateProfiles`), else the companion attack (not own), else a generated weapon of the
sheet with its own range and damage type (not own), else the
name with no range and the damage type of its tags (a
feature or spell weapon the browser generates, not own); a Copycat borrowed card counts only while its source actor is enabled; `slot` and `source` (the weapon row's instance ID) only for an own weapon
on a roll without `spelldamage`, as `RollMeta.weapon`, and with them `classifiers` (the weapon's or its profile's non-empty
list). A batch checks the trigger `scope` against it: `anyWeapon` needs a slot,
`primaryWeapon`/`secondaryWeapon` that slot, and `sourceWeapon` the workflow source's own weapon on the holder's own roll, and
`weaponClassifiers` one of its classifiers (`RollIdentity.classifiersMatch`; 403 otherwise). A roll message without a stored identity has its identity derived when a batch names it.

**Audiences.** A batch's rule may react to another character's roll that is visible to the acting player: `self` requires the
acting character to be the roller, `ally` requires another roller, `any` accepts both (403 otherwise). Posted-roll
changes of an `ally` or `any` rule apply to the other character's roll. Every sheet a client controls offers its after-roll
rules on each roll card (`rollbuttons.ts` asks each sheet); a sheet reads its own roll from its saved
request, and another character's roll from the message and its `rollIdentity` only (`postedRoll(..., viewer)`), with
the roller as a workflow actor other than `self` and no `source` weapon. Automatic rules run only for the sheet's own
sent roll. A `repeat` with advantage or disadvantage of another
character's roll needs that character's sheet and is blocked with the message ("The rolling character's sheet is unavailable.
Ask its player to make the reroll.").

**Wire and compatibility.** Additive: `rollIdentity` is an optional field of roll messages built by the host (older clients
ignore it), v2 claims are strings in the existing `featureUses` list, and the [batch](#host-batch-transactions) accepts a
`roll` without a posted-roll change (an older host rejects that request with its error). No message or field changes meaning for
older clients, so `OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION` are unchanged.

### Roll option effects, matching dice and attack outcome

**Option effects.** A roll option that starts an effect with the first roll that selects it is two rules with disjoint
conditions: `option-<id>` (condition `!hasEffect("<name>")`; the option's costs, uses, item and steps, then `applyEffect`; its row
notes "then stays active for the scene" or "as an effect" when it costs something) and `option-<id>-active` (condition
`hasEffect("<name>")`, `defaultOn`, note "active - no cost", the contribution steps only). While the effect is active the same row
comes back ticked, "active - no cost", with its roll contributions only (no blocker, cost, use, item, `steps` or second effect).
Both rules carry the option's `presentation.optionId`, so both give the roll the same `option:` tag. `hasEffect` matches the
active effect by its key, which is the name, or by its name. The effect commits with the roll's other options in one
[batch](#host-batch-transactions). The active row stays enabled while the option's cost cannot be paid. An item whose last
unit was used up keeps its active row.

**Matching dice.** `outgoingDamage.matchingDice: true` (a constant, like `combo`) makes a weapon damage roll carry
`damageRules.matchingDice`; the host doubles the matching dice when it rolls the damage (it never edits a posted damage roll),
and the roll is blocked on a host without Sacred Resonance. It does nothing on other rolls. The host shows the bonus under the
label of the option's own contribution (`RollResolver`).

**Attack outcome.** `event.roll.attackOutcome` is an identity field of the roll context (`""` by default; `hope`, `fear` or
`critical` only on a damage roll). The roll owner sets it on a weapon damage roll opened from the chat card of the attack it
follows; a damage dialog opened without an attack, and every other roll, leaves it empty. An option that requires a Hope or
critical attack uses the condition `event.roll.attackOutcome == "hope" || event.roll.attackOutcome == "critical"`. The field is
optional in roll data sent to the host and has no effect on the wire.

**Keeping an item.** `presentation.keepItem` has no effect on a roll option, as on a roll trigger: it is read only when a sheet
action uses up a consumable, and an option's item is consumed through `consumeItem` alone.

**After-roll limits.** After-roll `rollDifficulty`, `damageRules` and `adjustDamage` are blocked: no rule changes the difficulty
or the damage dice rules of a roll in chat or adjusts incoming damage from an after-roll rule (matching dice are a rule of the
damage request, above). Expending an option and the extra Hope die are described in
[Chat follow-ups, extra Duality dice and option dice](#chat-follow-ups-extra-duality-dice-and-option-dice); keeping an
effect through an option is `unlessOption` in [Effect lifecycle](#effect-lifecycle).

**Post-roll consequences.** A payment, an item and Fear changes of an after-roll rule commit with the change of the posted roll in
one [batch](#host-batch-transactions): a stale item, Fear or payment rejects the whole batch (409) and changes neither the roll,
nor a sheet, nor Fear, and a duplicate delivery is rejected by the roll claim (`AutomationBatchPostRollConsequencesTest`, and over
HTTP in `OnlineSessionServerTest.postRollConsequencesCommitWithTheRollChangeOrNotAtAll`).

### Chat follow-ups, extra Duality dice and option dice

**`Rule.followUp`.** An action or after-roll rule with a chat report may name another action rule of the same source that is
offered in the chat (`trigger.visibility` `chat` or `both`; validation codes `context` for a before-roll, passive or event rule
and for a rule with `presentation.noReport`, `reference` for an unknown rule, the rule itself or a sheet-only action). The sheet
adds `followUp: {rule, source}` to the run's report (`ActionReport`, the batch's `reports[]`), `source` being the instance key of
the run that produced the report. The host resolves it against that run: a run of the batch from that source whose rule (read
through its source's automation, `SourceAutomation`) declares that `followUp`, and the named rule is a chat action of the same
source; otherwise it rejects the batch (400). Two instances whose rules declare the same follow-up each get their own source. It
attaches the result to that report's chat message as `actionFollowUp: {name, id, label}` (the source's name, the rule ID, the
rule's label) plus `source` (the instance key) and `rule`. The chat card shows the follow-up's button with the rule's
`texts.chatButton` (else its label), disabled with the rule's blocker, and a click runs the rule on the sheet (`followUpButton`,
`bus.chatFollowUp`). The fields are additive: a host without them rejects the report field, a client without them ignores `source`
and `rule`. A chat damage button is such a follow-up: a chat action rule `<rule>-chat-damage` (`label` "Damage", `texts.roll`
`{source}`, `noReport`, one `requestDamage {spell: true, damageType: magic unless typed}`), which opens the spell damage dialog
titled by the source and pays nothing.

**After-roll `dualityDice extraDie`.** After a roll, `extraDie` takes `die` (`hope` or `fear`) and no `size`; the host rolls the
die and keeps the higher (see the [posted-roll table](#posted-roll-changes)). Before a roll it keeps its `size` (and stays
blocked by the roll dialog).

**Option dice (`RollDie.option`, `optionTag`).** A roll option whose tag a rule of its source reads (`optionTag("<id>")`)
carries the tag on its roll contribution (`RollContribution.option`); the host copies it onto that contribution's breakdown
entry (`option`, by label, the first untagged entry; an invalid tag is ignored), and `event.roll.dice[].option` reads it. Roll
data sent to the host may carry `dice[].option` (a string of at most 600 characters). Options of cards, items and effects tag the
roll (`option:<key>...`); a feature's option tags it only when a rule of the feature reads the tag, so every other roll keeps its
plain tags. Two patterns read option dice:

- *Expend on a face:* an automatic, `repeatable` after-roll rule `<rule>-expend` on any roll that carries the option's tag: a
  `forEach` over `event.roll.dice` collects `die.option == optionTag(id) && die.face == N`, and when any matches the pool is set
  to 0 with a report line. A matching Hope or Fear die never counts, since only the option's own breakdown entry carries the tag.
  An automatic repeatable run that staged nothing is neither committed nor reported.
- *Extra Hope die:* an automatic after-roll rule `<rule>-extra-hope-die` on the option's tag: `dualityDice extraDie hope`, then
  the dismiss pool set to 0 with a report line when the resource is empty. It does not run on a repeat of the roll (tagged
  `reroll`): the repeat copies the option's tag but pays nothing.

A repeat keeps each contribution's `option` (`rerollRequestFor`), so the expend check runs on it.

**Automatic rule order.** When automatic after-roll rules of a roll change its dice or outcome (`dualityDice` other than
`repeat`, `editDice` of the event roll, `rollOutcome`), the sheet commits every rule that changes the posted roll first (with
their flat modifiers, one batch per roll reference as [posted-roll changes](#posted-roll-changes) require), waits for the
host's update of the roll (`AutomationSheetOptions.rollUpdated`, fed by the client's `rollUpdate` messages through
`SheetBus.deliverRollUpdate`; at most 15 s), and then runs the other automatic rules on the changed roll, so the roll changes
apply before anything reads the outcome. The wait comes after the roll is in chat. Without dice or outcome changes, every
automatic rule commits together.

**`requestRoll.weaponEffect`.** With `weapon`, it names the key of an effect a top-level `applyEffect` step of the same rule
applies; `weapon` is then an action rule of that effect's automation with a top-level `requestDamage` of literal dice
(validation `value` without `weapon`, `reference` without such a step). The requested attack carries that damage as its feature
weapon and is tagged `v2weapon:<source>:<rule>` and `v2weaponEffect:<URI-encoded key>`; its chat Damage button runs the rule
on the newest applied effect of that key the source applied.

### Dice selection, dice of a pool and damage rerolls

**`selectDice {prompt, roll, where?, min, max, maxLimit?, as}`.** The player picks dice of a roll in a dice picker
(`Interactions.selectDice`, `DiceRequest`): each selectable die is a toggle showing its size (`dN`) and face, a die that does not
count toward the total is marked discarded, and the prompt is shown above them (the layout of the roll-modification dialog). With
`max` 1 a new pick replaces the old one. The step binds the picked positions in `roll.dice` (`die.index`) in ascending order, a
`{array: number}` of at most `max` (`maxLimit` with an expression maximum, at most 1000). `where` (a boolean with `die` in scope)
filters the dice; without it every die is selectable, the Hope and Fear dice included. Fewer selectable dice than `min` fail the run
before anything is asked, with diagnostic code `nodice`; an answer outside the selectable dice or the bounds fails it with
`interaction`. The pick is a local dialog: in an after-roll rule it runs after the roll is in chat and before any host round trip of
the rule. Pair it with an `editDice` of the same roll whose `where` is `contains(results.<as>, die.index)`. A `spend` after it must not
read its result (the sheet's cost preview does not run the picker). Validation: `roll` must be a `roll`, bounds as for `choose`
(`Dice maximum must be at least the minimum`), and `selectDice` is not allowed in passive or claim rules.

**Rules with nothing to pick or edit.** A dry run (the chat card's availability check) that fails with `nodice` at a `selectDice`
or at a posted-roll `editDice` that matches no die leaves the after-roll rule off the chat card, so dice triggers are hidden when no
die qualifies. Any other blocker still shows the rule disabled with its reason.

**`editDice.anyPool`.** A posted-roll edit may select Combo Strike and subtracted dice when its step says `anyPool: true`; the
operation carries the flag, the host matches it against an authorizing step with the same flag and edits such dice
(`PostedRollEdits.editDice` with `anyDie`). The Hope and Fear dice stay with `dualityDice`.

**`rollModifier.diceResource`.** A before-roll rule's dice contribution names the pool its dice belong to. The roll owner writes
the note `{label: "Dice resource", impact: <pool>}` on the contribution (`diceResourceNotes`), the host keeps contribution notes on
the breakdown entry, and the roll owner reconstructs `event.roll.dice[].resource` from it, so after-roll rules of any source (not
only the source of the option, unlike `optionTag`) find the pool's dice; the chat card's `rollContext` and the host's
`WarriorAutomation` read the same note. Validation code `context` outside a before-roll rule or without `dice`. Roll data sent to
the host may carry `dice[].resource`.

**`outgoingDamage.rerollBelow`.** A number value evaluated when the option is staged (`RollStage.rerollBelow`, the largest over the
staged options). The roll dialog sends a weapon damage roll with `damageRules.rerollBelow` set to the largest selected value; the
host rerolls every damage die below it once while it rolls, so there is no extra round trip before the roll. A host without
damage-die rerolls blocks the roll. Other rolls ignore it.

### Multi-target dice

Deathrun (one damage roll dealt to successive targets, losing a die each time) is built from **primitives, not a registered
handler**: the reusable part is "post a roll in chat again without some of its dice". No code is selected by a feature name, the
handler registry is empty, and another feature reuses it with its own JSON (a different `count`, dice filter, label or consequence;
the reuse fixture is "Chain Lightning" in `multi-target-dice.test.ts` and `OnlineServerRollsTest`).

**`repostRoll {where, count, prompt, label?, consequence?, unavailable?, as?}`.** Only in an after-roll rule's own steps
(validation code `context` before a roll, in an action or other rule, and in a template called after a roll; the
runtime also fails it in a template). The run evaluates `where` for each `event.roll.dice` entry (`die` in scope); a
selected die must count toward the total (a kept die, not a Combo Strike or subtracted die, else the run fails with
code `dice`), and a roll with Duality dice fails (`unsupported`, a copy would carry a second Hope reward). With
`count` or fewer selected dice it fails with code `unavailable` and `unavailable` (`{source}` is the source's name;
default "<source>: no dice are left to remove"). Otherwise it asks the `choose` interaction (options `Die <n>: <face>`,
IDs the dice's indexes, exactly `count`, no preselected die), emits `{type: "repostRoll", source, from: "event-roll", dice, label?,
consequence?}` and binds, as `as`, the number of selected dice that remain (no face is rolled, so the run knows it).
The sheet's pre-click probe stops at the step (`STOPS`), like other interactive steps.

The batch maps `dice` to positions among the message's faces as for `editDice` (`buildBatch`), and the run names its
roll as every after-roll run does. The host (`AutomationBatch.repostRoll`, `RepostedRolls.repost`) authorizes it like a
posted-roll change: an after-roll rule of the run's source with a `repostRoll` step whose `count` equals the number of
dice and whose literal `label` and `consequence` equal the operation's (403 otherwise), within the step's allowance. It
builds the new roll from its stored copy of the roll in chat: each removed die must count toward its breakdown entry's
total; an entry that loses a die keeps only its remaining kept dice, as plain dice per term (`4d8kh3` without one kept die
is `2d8`), and its constants; other entries are unchanged; the entry and roll totals lose the removed faces (twice in a `(...)*2`
entry, and a feature's dice-less doubling entry shrinks with them, as `PostedRollEdits.doubleIntoDoublingEntry`); the
message expression follows the entry. An entry that would lose every die, a Help Ally pool, a Combo Strike entry, a
Duality roll or a stale index is refused (400). The copy keeps the roll's tags, weapon, identity, recipient, actor and
contributions' `option` tags, gets a new id and time, drops claims, reward, outcome and `ref`, takes `label` if given
and shows `consequence` (with `{result}` as the new total) as its `featureRoll` under the source's name. The server posts
it after the batch's messages in the same store transaction (with the original roll's claim) and delivers it to the
roll's recipients. Nothing waits on the host before a visible roll: the batch is the request that makes the new roll
visible, after the player chose the die. Client-trusted like every roll operation: the host does not re-evaluate `where`.
Additive wire change (a new operation type an older host rejects), so `OnlineProtocol.VERSION` and
`RemoteCompatibility.VERSION` are unchanged. Each continuation copies the latest result, which gives the same dice and totals as
copying the first roll (`RepostedRollsTest`).

**Marking the run's dice: option tags on weapon damage.** On a weapon damage roll, the tag of a selected v2 option whose source
reads it (`optionTag`) is added to the roll's tags (see
[Chat follow-ups, extra Duality dice and option dice](#chat-follow-ups-extra-duality-dice-and-option-dice)), and an option with
`outgoingDamage.proficiency` also puts it on the weapon dice contribution (the first one, which its Proficiency scales,
unless it is tagged already), so `event.roll.dice[].option` marks those dice. Every other damage roll keeps its usual tags.
A die a feature maximizes in that tagged contribution (Versatile Fighter, `maximizeDie`) is a constant of its expression;
the contribution lists its sides in `maximized` (`RollContribution.maximized`), the host keeps the list on the breakdown
entry (`tagOptionDetails`), and `event.roll.dice` lists each as a kept die at its maximum with pool `maximized`, addressed
after the message's faces (`PostedRollRef.dice`). `repostRoll` can remove it (the host drops one constant of those sides);
a continued roll keeps a maximized die as the constant `+<sides>` (with `maximized`) rather than as a face. `editDice` refuses it
(code `dice`), having no face to edit. A half-Proficiency damage roll (Glancing Blow) refuses an option with a tag or
`minimumProficiency` (dialog blocker): the half-Proficiency host path replaces the roll's tags and checks only the options' own
Proficiency.

Deathrun's effect holds these rules:

- `option-<id>`: the option, before a damage roll, while `state.counter == 0` and the roll is a weapon roll that is not
  a spell's: `rollModifier 0`, `outgoingDamage {proficiency: 1, minimumProficiency: 0}` (the unfloored Proficiency plus one)
  and `setState counter + 1`.
- `option-<id>-continue` ("Continue <name>", `chatButton: "secondary"`, `noReport`): on a damage roll carrying the option's tag,
  `repostRoll` of one die where `die.kept && die.option == optionTag(id)`, `setState counter + 1`, and `removeEffect` of
  the run when one weapon die is left. The continuation is a chat button on the latest result with a die choice.
- `option-<id>-exhausted` (automatic, `repeatable`, `noReport`): on the run's first roll, `removeEffect` when it keeps at
  most one weapon die. The run ends with the roll that leaves one weapon die.
- `trigger-<id>`: "End <name>" on a roll with the tag.

The effect shows no remaining-uses badge; its counter is state.

**Pattern for host-built results after a roll.** A behavior that needs host-built results after a roll is a step, not a handler:
declare the step in `schema.ts` and the JSON Schema, validate its context in `validate/` and `AutomationValidator` (with shared cases
in `validation-conformance.json`), emit a closed operation from the runtime with client-chosen indexes only, map indexes in
`buildBatch`, authorize it in `AutomationBatch.authorizingStep` by a step of the run's own rule with equal literals, build the result
on the host from its own stored data, and post it in the batch's store transaction. A step that needs a choice asks an existing
interaction (`choose`) with options it computes. A registered handler (`options.handlers`) is the last resort: it would also need
registration in both live loaders, both validators' signatures and a host executor, none of which exist.

### Chat claims

**Data.** A rule's `invite: {rules, allowSourceOwner?, maxClaims?, excludeSourceActor?}` names claim rules of the same source
(`rules`: up to 20 IDs, may be empty) that other characters claim from the rule's chat report. Only an action or after-roll rule
with a report may invite (validation code `context`; `reference` for an unknown rule or one that is not a claim). A claim rule has
`trigger: {type: "claim", exclusive?, sourceOnly?, invitedBy?}` and a label. `exclusive`: the first claim of the report closes every
other one; `sourceOnly`: only the character whose rule posted the report may claim it, and the report then offers it to that
character; `invitedBy` (an exact source tag such as `feat:Rally`) offers the rule on the reports of that source of the same
character. A claim rule runs for the claimant: it may use only `spend`, `change`, `applyEffect`, `removeEffect`, `report`, `roll`,
`let`, `branch`, `forEach`, `call`, `require`, `requestAmount` and `choose`, its `spend`/`change` steps change core tracks only, and
no step names a `target` except a `change` of the inviting character (below) (code `context`, checked again by the runtime). So a
claim never writes the source's counters, state, pools or the posted roll.

**Invitation.** The sheet adds `invite: {rule, source}` to the inviting run's report (`ActionReport`, the batch's `reports[]`): the rule
that invites and the run's source instance key. The host resolves it against that run through the source's v2 automation and
rejects a report whose run rule declares no invitation (400). It attaches the `actionBenefits` wire shape to that report's chat
message with its eligibility (`attachActionBenefits`): `options: [{id, label, texts?, exclusiveClaim?, sourceOnly?, steps: [],
source, rule}]` (the option ID is the claim rule ID), `allowSourceOwner`, `maxClaims`, `excludeSourceActor`, `actorIds`,
`claimedBy: []`, `sessionId`, plus `sources: {<source key>: {name, kind, category, automation: {rules}}}` with the offered claim
rules, which the claimant's sheet runs. Instance keys are per sheet, so the host keys a report's source (and the options'
`source`) as `claim:<inviting character ID>:<instance key>`: two characters' sources never share a key, an effect a claim applies
carries that key as its `sourceKey` (so `replaceSource` stacking is per inviting character), and the claimed source never shadows a
source of the claimant's own sheet. The invitation names its source as the sheet was before the batch, since a consumable's last
use removes its row in the same batch (see [Consumables and tokens](#consumables-and-tokens)). It then offers the claim rules
other class features of the character invite by the inviting source's tag (`invitedBy`). A report with an invitation is committed
even without operations (`needsCommit`, `commitBatch`).

**Claim.** An option's button runs `bus.chatClaim(message, option)` on the claimant's sheet (`claimButton` in `sheet/sheet-actions.ts`): it
validates the report's source automation, runs the claim rule with the claimant as actor (the foreign source is an inactive source
of the run; its blocker disables the button), titles the report with the rule's label (or `texts.reportTitle`) and commits with
`claim: {message: {id, ts}, benefit}`. The batch's `source` and `rule` are the option's, its one declared source is the inviting
character's with `expected: null`, and it has no `runs` or `roll`. The host checks, in this order (409): the report is from this
session and offers benefits, the claimant is eligible, its player has not claimed one, `maxClaims`, `excludeSourceActor`, the
option, `sourceOnly`, an exclusive claim; then that the option is a v2 claim rule the batch runs, read (validated) from the claim
rules the host stored with the report, whose kind and name the batch must declare. The report carries the claim rules, so the
inviting character's current sheet is not read: a used-up consumable, or a card or item dropped since, still has its claims
honoured. The claim's operations may change only the claimant's own tracks and effects, and may mark or gain the inviting
character's core tracks (below; 403 otherwise); an applied effect names the inviting character as `sourceActorId` and the source's
key and name. A claim that leaves the claimant's sheet unchanged is refused ("No benefit available"). `claimedBy` is written to the
report in the same store transaction as the sheets and broadcast as a chat (or roll) update.

The claim's chat report and its lines follow the v2 runtime's wording; a claimed effect's `source` is the source's name, not the
benefit's label, and its `sourceKey` is `claim:<caster>:<key>`. An action roll's benefits are offered on the report that follows
the roll, not on the roll's card. An inviting report without other lines says "Used <label>." The sheet and the host check the same
limits; the host is authoritative.

**Changing the inviting character.** A claim rule's `change` step may carry `target: {expr: "event.claim.source"}` when it
`mark`s `hp`, `stress` or `armor`, or `gain`s `hope` (a cost or a reward of the inviting character, never a clear, a set, scars,
gold or a source resource; code `context` otherwise, in the TS and Java validators and the shared conformance fixtures).
`event.claim.source` exists only in a claim rule and is the actor handle of the character that posted the report. The host
attaches `sourceActor: {id, name, tracks: {hp, stress, armor, hope}}` to the report's `actionBenefits` (the character's core tracks as
the report was posted, from the sheet after the batch), and the claimant's sheet (`claimButton`) stages the inviting character from
it (every other stat of that snapshot reads 0), so no host round trip is needed to claim. In the batch the inviting character's
operations carry the staged `before`/`after`, but the host applies them to the character's live sheet (the report's snapshot goes
stale as the character plays): `before` is not compared and `after` is recomputed; Hope is capped by its track (`gainTrack`);
a mark that does not fit the free slots is refused (409), not capped, because the claimant has paid for all of it.
Only the character whose report it is can be named (`Claim.sourceActorId`), other characters' tracks stay 403.

For example, Share the Burden is `require` (some marked Stress and a free slot, "There is no Stress to transfer."),
`requestAmount` (1 to the smaller of the claimant's marked Stress and the inviting character's free slots), `change clear` Stress
for the claimant, `change mark` Stress and `change gain` Hope (`as: hope`) for the inviting character, and a `report` of the line
"Transferred N Stress from A to B; B gained H Hope.". Its claim button is disabled (with "There is no Stress to transfer.") when
there is nothing to transfer, the amount prompt is the generic one, the Hope the report states comes from the report's snapshot,
and a mark that no longer fits is refused with 409. Choosing allies and staging their Hope without a report to carry a snapshot
(Transfer Hope, Distribute Hope) is covered by [Host-linked actors](#host-linked-actors).

**Wire and compatibility.** Additive: `invite` is an optional report field and `claim` an optional batch field (an older host
rejects both with its error), `sources`, `source` and `rule` are optional fields of `actionBenefits` (an older client shows a
v2 option's button, whose claim request the host refuses). `OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION` are unchanged.

### Claim-opened feature actions and claim stacking

**`trigger.opens`.** A claim trigger may carry `opens: {effect, feature, rule}`: `effect` is the key of an effect the claim rule's
own `applyEffect` applies, `feature` the index in that effect's `features` (0-31) and `rule` an action rule of that feature's
automation that is offered on the sheet (`visibility` not `chat`); the validators (TS `opens`, Java `opens`, the shared conformance
fixtures) reject any other reference with code `reference`. Once the claim was applied (`ClaimButton.run` resolves `claimed` with
an `open` callback), the card's button handler starts it without holding up the card: the claimant's sheet takes its newest
instance of that effect, the nested source `effect:<id>/feature:<index>`, and runs the rule as its row's button does
(`runSourceAction`), so its action roll, costs and `endEffect` are the feature's own. A sheet that does not hold the effect yet
(the host's answer is still on its way) shows "<effect> is ready. Open its effect on your sheet to use its action." The host does
nothing with `opens`: it validates and stores the claim rule with the report, as for any claim rule. The feature is found only in
the effect the claim applies (for example Cannonball). A feature's own effects are linked to a Beastform only for its action rules
(`linkFormFeatures`), never for claim rules, so Cannonball's effect on the ally does not require the ally to hold the form.

**Claim stacking.** An effect may be applied both by a claim rule and by another rule of the same source. A claim's effect is keyed
per inviting character (`sourceKey` `claim:<actor>:<key>`, see [Chat claims](#chat-claims)), so the three ways of applying it
stack apart without a new primitive: the claim uses `replaceSource` (it replaces only the same caster's earlier claim, and another
caster's claim stays), the source's own host-run action `replaceSource` with its own key, and a browser action or trigger
`replaceKey` (which removes every effect of that key, a claimed one included). Tests: `claim-rows.test.ts` (runtime operations)
and `AutomationBatchClaimEffectsTest` (host path: the claim stays beside the claimant's own cast, replaces only the same caster's
claim, another caster's stays; a skipped removal is a 409).

### Special card actions and permanent effects

Special card actions (Mass Disguise, Night Terror, Vitality) and permanent effects use the following reusable primitives.

| Primitive | Contract |
|---|---|
| `startCountdown {name, start, values?}` | Runtime operation `{type: "startCountdown", source, name, start}` (name already formatted). `AutomationBatch` collects it (`Result.countdowns`); `handleAutomationBatch` adds each with a new ID to the campaign's countdowns, saved in the batch's store transaction (`CampaignStore.saveSheetsResultsAndCountdowns`, the `$countdowns` journal entry) and broadcast with the Fear. Refused in a claim batch. |
| `requestChatRoll.values` | Substitutions for the consequence's placeholders other than `{result}` (which stays for the host's total), evaluated when the step runs and formatted like `report.values`. Requires `consequence`; a `result` key is rejected. Without `values` the consequence may only hold `{result}`. |
| `requestChatRoll.takeDamage: true`, `direct: true` | A feature damage roll (`damage`, without `spent` or `host`) every player can take: the roll is also tagged `takedamage` (and `directdamage` with `direct`), and the chat draws it like a GM's adversary damage card (red stripe, damage-type tag, **Take damage** for every player, `web/src/daggerheart/damage-tags.ts`). `direct` makes it direct damage: the incoming-damage dialog opened from that button cannot mark Armor Slots (`damageDialog.directDamage`). A brewed potion's inverted Heal uses it. |
| `requestChatRoll.host: true` | The host rolls and posts the roll with the run's commit instead of the roll owner posting it first: the runtime emits a `hostRoll` batch operation `{source, label, count (1-1000), sides, bonus?, damage?, consequence?}`, `AutomationBatch` collects it (`Result.hostRolls`) and `handleAutomationBatch` rolls it and adds its roll card (`hostRollMessage`: the feature roll card, tagged `damage`/`damage,magicdamage`, the consequence under the source row's name) to the batch's messages, saved in its transaction. A refused batch posts nothing. The consequence may also read `{fear}`, the GM's Fear after the batch. Action rules only; a plain pool (no `spent`, `base`, `keep`, `minimumCount` or `action`; `sides` required). This is one round trip before the roll is visible. |
| `changeFear` (host) | A `gain` or `clear` applies to the campaign's live Fear (gain capped at the maximum); a `clear` of more than the live pool is refused (409). `before`/`after` are the browser's view and must be consistent with each other; they are not compared with the live pool (GM Fear is shared state others change constantly). `set` is absolute. `giveFear`/`removeFear` (see [Ended effects, effect toggles and Fear](#ended-effects-effect-toggles-and-fear)) give Fear up to the maximum and refuse to remove Fear the pool lacks. |
| effect `duration: "permanent"` | Stored as `until: "permanent"`. Never expires; the runtime (`dispatch.ts`, `protected`), `hasEffect(key, false)` (browser and `SheetQueries`), host watch removals (`EffectLifecycle`) and the batch (`removeEffect` and a replacing `applyEffect`, 403) treat it as protected like a DM-managed effect. A permanent effect has no `ends` or `while` (validator code `effect`; the batch refuses it too). The sheet's Effects list shows it as "Permanent (edit mode removal)" and removes it only in edit mode (`removePermanentEffect`, permanent-effect.ts), reversing its `permanentGrants`. |
| `grant {lifetime: "permanent", record}` | `stat` `hp` or `stress`, `amount` a whole number 1-100, `record` an effect handle held by the acting character. Operation `{type: "grant", source, stat, lifetime, amount, holder, effect}`. The host requires the record effect on the acting character, `until: "permanent"` and applied by the same source (so normally earlier in the same batch); it adds the slots, raises `total` to at least the slots and appends `{stat, slots, total}` (how much the total rose) to the effect's `permanentGrants` (at most 16). Edit-mode removal subtracts the slots (never below 0, marks capped), and lowers `total` by the recorded rise (never below the slots) (`removeVitality`). |

**Edit-mode removal.** Removing a permanent effect in edit mode is a plain sheet save: the host adds no check on the save path (no
work before a roll), and trusts the player's reversal (the game is played among friends).

**Examples.**
- Mass Disguise: a one-Stress `spend`, `startCountdown` "Mass Disguise — {actor}" at 8 and a guidance line as a report. Its report
  lists "spent 1 Stress", "started the countdown Mass Disguise — <name> (8)" and the guidance line.
- Night Terror: `requestAmount` (0 to `gm.fear`, button "Steal Fear and roll"), `changeFear clear`, then with Fear stolen a
  host-posted (`host: true`) physical damage `requestChatRoll` "Night Terror damage" of that many d6 whose consequence carries two
  lines (`values` for the stolen amount, `{fear}` for the remaining Fear), else the two lines as reports. It is one request: the
  host checks the stolen Fear against its live pool, discards it, pays the use and posts the roll together. The amount dialog
  shows a prompt and does not poll the live Fear pool (the host checks the live pool); with no Fear stolen its "remaining" line
  shows the Fear the sheet read.

**Vitality.** The Vitality card runs with card vaulting (see [Card vaulting](#card-vaulting)): `require` the saved
`state.vitalityBenefits` is empty and the character holds no effect "Vitality" ("Vitality has already been used permanently."; the
state is the reserved legacy slot of the sheet's `vitalityBenefits`, so a card used before stays used), `choose` exactly two of
`hp`/`stress`/`thresholds` ("Choose exactly two distinct benefits."), one `branch` per combination that applies the permanent effect
"Vitality" (the +2 thresholds a passive `modify` of that effect, its text "Permanent benefits: ...") and a recorded permanent `grant`
of one slot per chosen track, then `moveCard {operation: "vault", permanent: true}`. It runs only on a domain card and takes no
declared cost (it pays only the source's uses).

A sheet that lists `vitalityBenefits` but holds no Vitality effect gets the permanent instance from `migrateVitality` (browser
vitality.ts, run by `normalizeSheet` and engine sync; host `SpecialCardActions.migrateVitality`; shared fixture
`vitality-migration.json`): the +2 thresholds a passive `modify`, the already granted slots recorded as `permanentGrants` (never
granted again), and the marker `vitality: true`, by which it recognizes the instance and creates no second effect.
`removePermanentEffect` of a marked effect sets the removal markers (`vitalityEffectRemoved`, `vitalityRemoval {effectId,
editMode}`), so `migrateVitality` does not re-create it, and the host's Vitality save check (`SpecialCardActions.preserveSave`)
reads the instance's `permanentGrants` as the reversal it expects.

### Hope reward alternatives

On a roll with Hope the roller may take a reward **instead of** the Hope claim (a second chat-card button: "Gain a Slayer Die instead
of Hope", "Gain 1 Favor instead of Hope", "Remove 1 Fear instead"). The primitive is generic, `rollReward {instead: true}`; it names
no feature.

**Shape (`isInsteadRewardRule`).** An *alternative reward rule* is an optional after-roll rule of the roller (`trigger.activation:
"optional"`, audience `self`, not `repeatable`; a `label`, `texts.chatButton` and `presentation.chatButton: "primary"` place and word its button) with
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
not yet claimed, with Hope and not critical (a critical's Stress clearing has no alternative). It sets `rewardClaimed` on the roll,
which the batch's transaction saves and broadcasts with the rule's other changes, so the claim and the reward commit or fail
together, and a standard claim afterwards (or another alternative) is refused (400, "already claimed"). The rule's condition stays
with the client, under the roll trust boundary. `/api/roll-reward` reads v2 sources only.

### Armor clears, ally-damage offers and roll records

Three reusable extensions, with no registered handler (each in `schema.ts`, the JSON Schema, both validators where a constraint
applies, and the shared conformance fixtures):

- *Event `armor.cleared`* (`event.armor {requested, cleared}`): every Armor clear of a character runs its equipped armor's
  `armor.cleared` rules. Only armor may hold one, never an effect (code `context`, "An armor.cleared rule runs only from armor, not from
  an effect"), and its steps are literal changes of HP, Stress or Hope only (`isLiteralTrackChange` without the Armor track; code
  `context`): an Armor change would clear Armor again, and the host reads the rule on the sheet before the clear's rewards, so the
  rule never depends on the clear's own result beyond `event.armor`. The producers: the code-owned clears through `armorOverflowHope`
  (engine.ts: damage rewards, rest repair; `armorCleared` in lifecycle.ts applies the rules, and names a rule that cannot
  run, for example an armor that is not a runnable v2 source, in a report line instead of dropping it), the v2 runtime's `change
  clear` of the acting character's Armor track (`Execution.armorCleared`, staging the changes as ordinary operations of the run), a
  workflow's `change clear` of ANOTHER character's Armor track (the host runs that character's armor rules on its sheet in the same
  batch, `AutomationBatch.targetArmorCleared`, with the requested and cleared slots of the applied operation, and adds "<name>:
  <line>" to the batch's reports; the browser holds no other character's sources), and the host's own clears
  (`OnlineSessionServer.armorOverflowHope` and `overflowGain`, through `ArmorFeatureRules.armorClearedSteps`, which evaluates the
  condition with `PassiveStatFold.eventCondition`). The report line names the armor's feature, else the armor ("Overflowing: gained 1
  Hope."); `RuntimeSource.label` carries the feature name of an armor or weapon row for it. A later operation of the same
  batch on the target's Hope reads the value before the host's gain (409), as for any host-applied change.
- *Action trigger `offer: "allyDamage"`*: the action is also offered on another character's incoming-damage chat report (the chat
  card's `incomingReactionButtons`), titled by its chat button text, disabled by its blocker, and run as from its row
  (`allyDamageReactionButtons`, `bus.allyDamageReactions`). It is the explicit selector for reacting to an ally's incoming damage,
  which is not a roll tag. Each action is used at most once per damage report and character: its button is disabled once
  started (a run that throws before anything is posted re-enables it). The memory is the client's (this session), since the report is
  a chat message without a host claim.
- *`requestRoll.record {name: NumberValue}`* (1-8 names, local identifiers): the run evaluates each to a whole number from 0 to
  1000000 and the roll owner tags the posted roll `v2record:<name>:<n>` (the `v2weapon:` transport; the host stores tags as they
  are). After-roll rules read it with the expression function `rollRecord(roll, "<name>")` (a literal name; 0 when the roll carries
  none), which is outside the host evaluation subset (the host evaluates no posted roll's records). A function is used instead of
  an `event.roll.recorded.<name>` field, which would need open-keyed record types. For example Unleash Chaos's damage rule posts
  its chat roll from the sheet (`requestChatRoll`, folded out of the batch) with the recorded count, the after-roll run's batch
  carries only its per-roll claim, and the host keeps the cast roll's tags as posted. So the spend applied is the cast's own
  record, never the current pool; the count is
  client-trusted like every roll result. Unleash Chaos's damage button is disabled with its refusal text for a cast without
  recorded tokens. The cast roll is posted by the sheet and its token spend commits after it.

**Attachments.** The attachment code reads a v2 item's `attach` step (`attachmentDef`) and merges a v2 attachment's automation
into its gear's v2 automation field by field: `rules` and `notes` are appended (gear first, then each attachment in order);
`texts` and `presentation` keep the gear's fields and take only the fields the gear lacks from the attachment; every other field
keeps the gear's value when it has one. An attachable item holding v2 automation offers the Attach control. The attach blocker
refuses mixing a v1 and a v2 block (visibly, "<gear>'s automation and this attachment's use different automation formats."), or
two rules of one ID; a v1 block without content (`{}` or only empty lists; no maintained gear has one) counts as no automation,
so the attachment's v2 block replaces it.

**Tests.** `armor-clear-reaction-and-attachment-rules.test.ts` checks Overflowing over every code-owned clear (400 random clears,
rest repair, Valor-Touched damage rewards) and the runtime's clear (staged Hope and line), Valorstone's attach blocker and its
Resilient option over 200 random damages, Hideous Retribution's rules, and Unleash Chaos's cast (amount, spend, tags, blocker)
and damage (count per recorded tokens, refusal, failed cast). `domain-card-view.test.ts` and `rollbuttons.test.ts` run Hideous
Retribution's ally reaction from the chat card to the posted reaction roll. The host applies batches of the same mechanisms,
built from test catalog entries, in `AutomationBatchArmorClearAndTokensTest`, which also checks the host's `armor.cleared` read;
`MitigationRulesTest` reads Valorstone's attached option on the armor; `OnlineSessionServerTest` runs the live Reservoir Plate
through the incoming-damage rewards and refills the live Unleash Chaos on a new session. The roll tags are additive wire data;
they do not change `OnlineProtocol.VERSION` or `RemoteCompatibility.VERSION`.

### Use restores, claimed pool bindings and displayed values

One reusable step and three small extensions, with no registered handler or feature name (each in `schema.ts`, the JSON Schema,
both validators where a constraint applies, and the shared conformance fixtures):

- *Step `restoreUse {prompt}`* (an action or after-roll rule, code `context` "restoreUse requires an action rule or an after-roll
  rule"): the player picks one spent limited use of the acting character or of another character with a host-linked copy, offered
  as "<character>: <feature> (<used>/<max> used, <period>)" (the acting character's first), and the run emits `{type: "restoreUse",
  source, holder, key, used, name, actorName}` and lowers the staged listing; no spent use fails with "Choose a feature with a
  spent limited use.". The listing is the `spentUses` of a host-linked copy (`LinkedActors`, `linkedSpentUses`): the Splendor
  listing (`splendorLimitedFeature`) of every v1 `usage` entry and v2 counter of a rest, scene or session period, keyed
  `v2:<source>/<counter>` for a counter, with the source's name, the uses spent and their maximum, without the text (at most
  200; a DM-managed effect's use is never listed, so its name stays private). A copy's `spentUses` go only to the character's own
  player and to players of a character holding a source with a `restoreUse` step (`linkedActorsMessage(player)`,
  `holdsRestoreUse`: its own automation or a domain card's catalog automation); every other player's copy leaves them out. Only
  the changed character's copy is rebuilt on a change. The sheet's own uses are read from its own copy
  (`selfSpentUses` -> `AutomationSheetOptions.selfUses` -> `sheetContext({selfUses})`); `ActorSnapshot.spentUses` is not readable by
  expressions. The batch (`AutomationBatch`, operation `restoreUse`) loads the holder's saved sheet (`automationBatchTargetIds`; 403
  for a disabled or sheetless character), accepts the operation only from a rule of the run's source that declares the step (403),
  never in a claim (400), and refuses it when the live sheet no longer shows the listed uses spent (409, "That limited feature use
  changed while this workflow was running") and a use of a DM-managed effect (403); it then lowers that use by one
  (`SplendorActions.restore`). The report line is "<character>: restored one use of <feature>" (for example "Ally: restored one
  use of Second Wind"), titled by the trigger's label. For example Invigoration restores a use this way; it lists only characters
  with a host-linked copy (the caster's own uses from its copy), without the features' text, and offline it has nothing to
  restore.
- *`presentation.explicitReport` on after-roll rules* (TS and Java validators, message "explicitReport must be true and only applies
  to action and after-roll rules"): an after-roll rule may report only its own `report` lines, as an action rule may.
- *Claimed effects bind the inviting character's pool*: a claimed effect's `sourceKey` is `claim:<inviter>:<source>`
  ([Chat claims](#chat-claims)); the host's `LinkedGrants` reads its `bindPool {actor: "source"}` binding at that source of
  the inviter (`sourceBindings`), so its mirror holds the inviter's pool and its drops are spent there (the host-kept mirror of
  [linked pools](#item-held-grants-and-bound-source-pools)). For example Zone of Protection's claimed effect binds the caster's
  Protection pool this way. A zone use is committed with the damage's sheet save (the holder's mirror drop, settled on the
  caster's pool); two allies applying the zone from the same stale value can both reduce by it, and a drop the caster's pool no
  longer holds is refused. The caster's marker is removed by the last step (and by the long rest).
- *`display` on `resource` and `bindPool` steps* (a number value, TS and Java validators and the JSON Schema, the shared
  conformance fixtures; presentation only): the number the sheet shows for the resource instead of its stored value, in a
  read-only field (a displayed value cannot be set by hand). `ResourceView.shown` carries it and `ResourceView.value` stays the raw
  value that costs, rules and availability read. A `bindPool` with a `display` is listed too, under its `label` (else the pool ID):
  it is the holder's field for a pool the holder does not declare; a binding without `display` shows no field. A binding of the
  applying character's pool (`actor: "source"`) is not listed on that character's own sheet (`RuntimeContext.ownActor`, from the
  sheet's `actorId`), where the character's own resource already shows the pool, so a caster who joins their own zone sees one
  field.

**Rest repair and `armor.cleared`.** The resting character's own Armor clears in a rest (the dialog's Repair move, a rest rule's
`change clear` of Armor) run the equipped v2 armor's `armor.cleared` rules in the browser (`armorOverflowHope` in rest.ts and
rest-rules.ts), once per clear. The host's rest request, which a rest with host work commits, does not run them again for the
resting character (it trusts the rest's sheet). Its rest check (`BoneValorRules.restGrantsHope`) bounds the Hope a rest may gain by
Prepare ("The selected downtime moves do not grant that much Hope.") unless a rule the rest runs gains Hope; an active armor with
an `armor.cleared` rule that gains Hope counts as such a rule.

**Tests.** `zone-of-protection-and-invigoration.test.ts` checks both entries: the rules and the plain-roll rule's rejections, the
zone's cast (use, steps, marker, line, invitation and batch), the claimed zone's damage over four amounts and all six values (HP
marked, severity, the host line, one step spent per use) and its end after the sixth, Invigoration's Hope roll (amount, Hope paid,
plain d6 dice, the card lines, the trigger's tag and face gate), the restore (the offered listing, the operation, the staged
listing, the line and the batch) and its failure without a spent use. The `spentUses` of a host-linked copy and the `restoreUse`
batch operation are additive wire changes; they do not change `OnlineProtocol.VERSION` or `RemoteCompatibility.VERSION`.

Run the focused foundation checks with `npm test -- src/automation` in `web`.
Build/resource validation follows the browser contract in [`ARCHITECTURE.md`](ARCHITECTURE.md#browser-resources-and-validation).

## Effects

### Effect lifecycle

The effect lifecycle ends effects a character holds and keeps resources bound to effects in step. Claims, linked grants and
mitigation build on it. It runs on stored effect instances: an `applyEffect` the host committed is stored on the holder's sheet as
the effect definition without `duration`, plus `id`, `until` (the duration), `source`, `sourceActorId`, `sourceKey` and `params`
(`AutomationBatch.apply`). An instance carries the effect's `key`. DM-managed (`dmManaged`) effects end only through the host's
lifecycle, by their own `ends` and `while` (see [DM custom effects](#dm-custom-effects)); the browser's lifecycle leaves them to
the host, since a player's save cannot remove one.

```mermaid
flowchart TD
  AP["applyEffect in a committed host batch: AutomationBatch.apply"] --> SK["Stacking and group remove the holder's earlier effects they replace"]
  SK --> HE["Held instance on the holder's sheet: id, until, source, sourceActorId, sourceKey, params"]
  HE --> AC["Active: its automation is a nested source of the holder"]
  AC --> EV["End event of the holder, one of END_EVENTS: endEffects in the browser, EffectLifecycle.end on the host"]
  EV --> WH{"when holds and unlessOption not selected?"}
  WH -- no --> AC
  WH -- yes --> CN{"count-th counted event?"}
  CN -- "no: endProgress keeps the count" --> AC
  CN -- yes --> XL["effect.expired rules run, cause lifecycle"]
  AC --> SE["Holder state changes: settleEffects in the browser, EffectLifecycle.settle on the host"]
  SE -- "while holds" --> AC
  SE -- "while is false" --> XL
  AC --> RS["A rest ends its duration: expireForRest"] --> XD["effect.expired rules run, cause duration"]
  AC --> SC["Scene or session end, a removeEffect step, a replacement or the holder dismisses it"] --> RM
  XL --> RM["Removed from the holder's sheet"]
  XD --> RM
```

**Effect data.**

| Field | Meaning |
|---|---|
| `ends: [{event, when?, count?, actor?, unlessOption?}]` | The effect ends on the `count`-th (default 1) `event` of its holder for which `when` holds (no `when`: every such event). Counts below `count` are kept on the instance as `endProgress {<end index>: n}`. `when` reads the event's scope (`eventScope` in `validate/`), the effect's `params` and the holder (`actor`), not the automation's declarations. `unlessOption` names a before-roll rule of the effect's own automation (by `presentation.optionId`, checked by the validator, code `reference`): the end does not count an event whose roll selected that option of this instance (its roll tag `option:effect:<instance id>:<option>`, or `option:effect:<instance id>:roll:<option>:<option>`). `actor: "source"` ends (an event of the actor that applied the effect, the instance's `sourceActorId`) are run by the linked-grants producer: only on `damage.after`, whose data is then `{damage: {severity}}` (see [Linked grants and source ends](#linked-grants-and-source-ends)). |
| `while` (boolean) | The effect lasts only while this holds. It reads the effect's own scope: the resources its automation declares or binds (`resources.<id>`), its state, `params`, `gm`, `character` and the holder; there is no `event`. |
| `onlineCondition {id, iconId?}` | A map token condition shown while the effect lasts (the host's `OnlineTokenConditions.actorConditions` reads the stored instance). `hidden`, `restrained` and `vulnerable` are built in (a browser leaves a token with the Hidden condition off its map unless the player controls the token, which it then draws faded; the DM's map draws it faded too): the effect must carry their name (`Hidden`...) and, if given, their icon (validator code `effect`; the batch rejects it too). |
| resource step `while` (boolean) | The shared pool of the resource holds 0 while this is false. Only a resource with `pool` may have it (code `resource`). |

**Events and their producers.** Nothing host-bound comes before a visible roll: roll events are produced after the roll is
posted, and the damage events where damage is applied.

| Event | Data | Produced by |
|---|---|---|
| `damage.after` | `{damage: {amount, severity, markedHp, type}}`; `amount` and `severity` are 0 for a negated hit | the browser's damage application (`applyDamage` in `damage.ts`), after HP and costs are marked |
| `hp.marked` | `{marked: {count, damage, stress}}` | two kinds, each produced once per HP rise: `damage: true` from the browser's damage application, when the damage marked HP, with `count` the HP the damage itself marked (not HP an option's cost marked) and `stress` the Stress its costs marked; `damage: false` from the host for any normalized saved sheet change that marked more HP (`HostEffectLifecycle.afterChange`; a manual mark, an action's HP cost, the save that follows a damage application), with `count` the HP rise and `stress` the Stress rise of that change. A hit that marks no HP produces none |
| `damage.dealt` | `{damage: {amount, type}}`: the posted damage total, `magic` for `magicdamage`/`spelldamage` | the host when the holder's roll tagged `damage` is posted (`HostEffectLifecycle.afterRoll` from the roll handler, for every damage roll the holder's owner sends; or from the host's transactional card-option roll, which does not pass through the roll handler). The roll is in chat before it runs: nothing waits on it |
| `attack.made` | `{roll}`; the host supplies `kind`, `tags` and `total` | the host after the holder's roll tagged `attack` is posted |
| `action.used` | `{action: {source}}`; `source` is the roll's label | the host after the holder's roll tagged `action` is posted |

`while` conditions and resource `while` conditions settle whenever the holder's state changes: in the browser from
`syncEffectDependencies` (after every sheet change and render), on the host after every normalized sheet change
(`normalizeDeathChanges`, which also runs after every [host batch](#host-batch-transactions)) and after the roll events.
Settling ends effects whose `while` is false, repeatedly until none ends (an effect can require one that just ended), then sets to
0 every shared pool whose declaring resource's `while` is false.

**Interface.**

- Browser (`web/src/daggerheart/automation/lifecycle.ts`): `endEffects(sheet, {event, data, rollTags?})` and `settleEffects(sheet)` change
  the sheet in place and return `{ended, zeroed, problems}`. Conditions are evaluated with `ruleCondition` in the effect's own
  `RuntimeSource` (`effect:<id>` from `sheetSources`, or the effect's `params` alone when it has no automation). The sheet is
  saved like any other sheet change.
- Host (`dmmt.online.automation.EffectLifecycle`): `end(sheet, actorId, Event, folds)`, `settle(sheet, actorId, folds)` and
  `rollEvents(roll)`, with `Event(name, data, rollTags)` and `Result(ended, zeroed, problems)`. `folds` builds the sheet's
  `PassiveStatFold`, whose `lifecycleCondition(sourceKey, effect, condition, event)` and `idlePools(problems)` evaluate in the
  same source scope as the browser (`HostEvaluator.evaluateLifecycleCondition`: the host subset plus a caller-supplied `event`
  root, `HostSubset.checkLifecycle`). `dmmt.online.HostEffectLifecycle.afterRoll` and `afterChange` are the producers; the
  caller saves the sheet in the store transaction of the change that produced the event.
- A condition that cannot be evaluated keeps the effect (or the pool) and is reported: on the damage report and the roll
  card line, in the host log for a sheet change (every later change would repeat it), and as a console warning from the
  browser's settling.

A new event needs a producer at the place where its state change happens, in the browser and on the host: build the event data of
its `eventScope` and call `endEffects`/`EffectLifecycle.end` there, after the state change it reports and never before a visible
roll. A mitigation option that keeps an effect (see [Incoming damage and mitigation](#incoming-damage-and-mitigation)) is an
`unlessOption` naming that option; the mitigation producer passes the selected options' tags as `rollTags`.

**Prepared modifiers.** A single-use roll modifier of an effect is an optional before-roll rule of the effect, on by default
(`prepared-<i>`, label `prepared`, `optionNote` "ready - already used up"), that adds the bonus and removes the effect by its key.
It commits with the roll's other options after the roll is sent. Its roll tag is `option:effect:<id>:prepared-<i>`; no selector
reads it.

### Ended effects, effect toggles and Fear

Ending an effect, toggling one and changing Fear use existing steps; the host commits them as operations of the
[host batch](#host-batch-transactions) (`removeEffect`, `applyEffect` and `changeFear`), so the host has no code of its own for
them.

- **Ending an effect** from a sheet action, an effect's action or a roll option is a `removeEffect` of the effect's key after the
  rule's steps; an option's removal commits with the roll's other options after the roll is sent. In an action the host runs, the
  `removeEffect` is the first step, so the effect ends before the other steps apply. DM-managed effects stay. A roll trigger's
  effect end is a per-roll claim (see [Per-roll claims and audiences](#per-roll-claims-and-audiences)). A removal of an effect
  that already ended is a no-op.
- **Toggling an effect** from a sheet action is a leading `branch hasEffect(<key>, false)` (the second argument leaves out
  DM-managed effects, so the toggle ignores a DM-managed effect of the same name): `removeEffect` when active, else `applyEffect`
  (stacking `replaceKey`); the cost is paid either way.
- **Fear** on a roll trigger: gaining is `changeFear gain 1`; removing is `require gm.fear >= 1` ("There is no GM Fear to remove.")
  then `changeFear clear 1`, so the removal is shown unavailable while there is no Fear. Both commit with the rest of the trigger's
  batch against the campaign's live Fear: a gain or clear applies to the live pool and a clear of more Fear than it holds is
  refused (see [Special card actions and permanent effects](#special-card-actions-and-permanent-effects)).

The report lines are the generic ones ("gained 1 Fear", "cleared 1 Fear", "ended X", "gained X").

### DM custom effects

The DM's Effects window (`DmEffectsDialog`, [Effects](ONLINE_PLAY.md#effects)) builds an effect from typed rules (a preset of
the campaign's `effect-presets.json` stores exactly this definition); the host (`DmCustomEffects.create`) stores it on
each selected character as a typed instance on existing primitives (shared fixture `dm-custom-effects.json`: each dialog
`definition` and the instance built from it):

| Definition (Effects window rule) | Instance |
|---|---|
| name, kind, duration, text | `key` and `name` (the name), `kind`, `until`, `text`, `id`; `stacking: "stack"` (applying from the Effects window replaces an instance of the same name) |
| description (`text`) | the effect's `text` is the description alone (narrative rules add no lines; the modifier badges still show); without one, `text` is the narrative lines |
| token icon (`iconId`, optional) | `onlineCondition: {id: <instance id>, iconId}`: a custom token condition with the effect's name, shown on the character's tokens while the effect lasts (`iconId` one of the custom condition icons; the name then at most 80 characters) |
| protection | `dmManaged: true` on the instance (host-stamped, never authored; an effect a source applies cannot carry it) |
| stat and roll modifiers | effect rules `modifiers-<i>`: passive `modify`, `hpSlots`/`stressSlots` a source-lifetime `grant` of `hp`/`stress` (folded into the track capacity by the browser and `DmCustomEffects.reconcileCapacity`), roll modifiers automatic before-roll `rollModifier` rules (`magicdamage`/`spelldamage` select the roll by that exact tag, `source:<tag>`); a penalty die is a subtracted `rollModifier` die ([Subtracted dice](#subtracted-dice)) |
| roll options | optional before-roll rules `option-<id>` (`rollModifier`, `dualityDice` advantage/disadvantage, a preset's `hopeDie`/`fearDie` (20) as `replaceDie` and `advantageDie`/`disadvantageDie` (4–100) as those operations on Duality rolls only, `spend` costs, `defaultOn`, the effect's `selectionGroup`) that commit after the send like any option |
| resource actions | action rules `action-<id>`: `spend` costs, then `change` (`clear`/`mark`/`gain`, Hope cleared down to 0) |
| mitigation | the effect's own `damage.before` rules (see [mitigation rows](#stored-rolls-stored-damage-and-effect-instance-bindings)) |
| uses | the number state `dmUses` (`initial` the remaining uses, `max` the total) and `while: state.dmUses > 0` |
| uses spent by the selected option or action | each option and action rule starts with `require state.dmUses > 0` ("This effect has no uses remaining.") and ends with `setState dmUses = state.dmUses - 1`; the options share one selection group, so a roll spends one use |
| uses spent by rolls of a tag | an automatic after-roll rule `dm-use-on-roll` (`presentation.noReport`, description "Expires after <roll> rolls") whose condition matches the roll (`event.roll.hasDuality` and the tag, or for a damage tag a non-Duality roll tagged `damage` and the tag; shared fixture `rollMatching`); options and actions then spend no use |

**Lifecycle and protection.** The use state is written by the option, action or after-roll rule's own batch (the instance is
unchanged, so `DmEffectProtection` accepts it); the host's effect lifecycle settles `while` after the batch and removes the effect
with its last use, when the spend of that use commits (not in the message of the roll that spent it). The runtime reads
`dmManaged` as a protected effect (`hasEffect(key, false)` ignores it, stacking and `removeEffect` keep it), the batch refuses to
remove or replace it (403), and a saved sheet that adds, changes or drops it is refused except at its rest expiry; scene/session
expiry and DM removal are unchanged. Host reads go through the accessor: `usesRemaining` (the saved `dmUses`, else its declared
initial value) and `usesMax`, which the DM dialog shows. The sheet's use count and badges are read by `daggerheart/dm-effects.ts`.

**Rolls.** A DM option is part of the player's ordinary roll; its use and costs commit after the send (no host round trip before
the roll). Roll expiry runs in the holder's browser after the roll is visible, like every automatic after-roll rule: it runs only
while the rolling sheet's view is open (`SheetBus.rollPosted`), so a roll whose sheet view was closed before the host broadcast it
spends nothing. A transactional roll is broadcast before the host answers, so the sheet records the roll before sending it
(`sendRoll`) and its automatic triggers still run. No primitive runs after-roll rules on the host, so roll expiry cannot move there.

#### Subtracted dice

`rollModifier.dice.subtract: true` subtracts the dice from the roll instead of adding them. It expresses a penalty die (written
with a leading minus, `-1d6` or `-d6`):

- **Roll formula and breakdown.** The roll owner writes the dice as a negative term: the contribution's expression is
  `<value>-<count>d<sides>` (`0-1d6`, labelled like any contribution of the rule: the source name for a passive roll modifier,
  the applied label for an option), the roll's expression ends in `-1d6`, and the option row and the DM effect's badge show
  `-1d6`. A `bonus` keeps its own sign (`-1d6+2` subtracts the die and adds 2); a count of 0 adds only the bonus.
- **Host.** The host rolls the term as any subtracted die (a negative face that lowers the total, like a disadvantage die); no
  host step reads `subtract`, and there is no round trip before the roll.
- **Edits.** A posted-roll edit sees the die as `event.roll.dice[].pool == "subtracted"`, so `editDice` cannot reroll, double,
  set or remove it unless the step has `anyPool`, and damage dice selection and maximizing skip it.
- **Context.** Only a before-roll rule subtracts dice; an after-roll `rollModifier` (added to a roll in chat by the host) cannot,
  and the host batch refuses a posted-roll `rollModifier` with `subtract` (unknown field).

### Watch rules, effect expiry, counter maxima and pool checks

**Watch rules.** A `watch` rule runs when its trigger `condition` crosses its `edge` between the sheet as it was and as it is
(`enter`: false then true, `exit`: true then false), in sheet and rule order; a source absent from one of the two states reads its
condition as false there (a source that left the sheet still runs its `exit` rules, from its previous copy). Only the watched state
crosses an edge: the previous sheet is read with the *current* definitions of the rows (by `instanceId`) and effects (by `id`) both
states hold (`withCurrentDefinitions` in lifecycle.ts and `EffectLifecycle`), so a catalog refresh that changes a source's rules is
no edge. Its rule `condition`, if any, must also hold when it runs. Every watch rule runs on exactly one side:

- *Host-applied* (`isHostWatch` in lifecycle.ts, `SourceAutomation.isHostWatch`): every step is an `applyEffect` without `target`
  or effect `bindings`, or a `removeEffect` without `target` (literal track changes and a literal `lockedHp` also qualify, see
  [literal track changes](#watch-conditions-cast-bound-claims-and-effect-state) and [`lockedHp`](#mutagens-locked-hp-and-party-downtime)). `HostEffectLifecycle.afterChange`
  runs them first on every normalized sheet change (every sheet save and every [host batch](#host-batch-transactions), through
  `normalizeDeathChanges`; previous = the stored sheet), with `EffectLifecycle.watch(sheet, previous, actorId, folds)`, then the
  [lifecycle](#effect-lifecycle) events and settling. The conditions are evaluated through
  `PassiveStatFold.hostWatches()`/`watchCondition` in the source's scope (host subset, no event). `applyEffect` stores the effect
  exactly as the host batch does (`AutomationBatch.apply`: the definition without `duration`, plus `id` `watch-<uuid>`, `until`,
  `source` = the source's name, `sourceActorId`, `sourceKey`, empty `params`), after removing what its `stacking` replaces;
  `removeEffect` removes every non-DM-managed effect of the holder with that key, as the runtime does, or with
  `removeEffect.fromSource: true` only those the running source applied (their `sourceKey`). Problems are logged and keep that
  rule from running.
- *Browser-run* (every other watch rule): after each saved local change, the sheet's synchronizer (`SheetSave.onSaved`, wired by
  `hostSheetOptions` as `watchSaves`) hands the sheet the change started from to `runWatchRules` (sheet/sheet-actions.ts), which
  takes the transitions from `watchRuns(before, after)` (lifecycle.ts) and runs each rule without interactions on the current
  sheet, committed through the host batch as its own request with its report. A read-only sheet, or one without a commit path,
  runs none. After a merged save conflict the change starts from the host's sheet it was merged onto, so an edge is not crossed
  twice.

Neither side runs anything before a visible roll: watch rules react to saved sheet changes only. The browser's listener runs in a
later task after the flush resolved (a roll awaiting the flush never waits for it), and `watchRuns` returns at once when neither
sheet holds a browser-run watch rule (`holdsBrowserWatch`, a scan before any source is built); otherwise the unchanged sources
reuse their validation, since the previous sheet carries the current automation objects. The watch rules run where the host
normalizes a change (saves and batches), not on every store write (a compendium add to carried gear equips nothing). A browser-run
watch rule sees saved local changes, not host-side changes.

**Equipped-armor effects.** An armor that grants an effect while it is the equipped armor (for example Vowkeepers Panoply) holds two
host-applied watch rules on `equipped("armor", source.id)`: `equip-effect` (`enter`, condition `!hasEffect(<name>)`, `applyEffect`
with stacking `stack`) and `unequip-effect` (`exit`, `removeEffect` of the key with `fromSource`, so only the effect the armor
applied goes). `source.id` is the armor row's catalog ID on both sides (`sheetSources`, `PassiveStatFold.prepare`), and `equipped`
compares catalog IDs, so the row must be catalog-linked (rows copied from the compendium are).

**Reactive armor.** Effects kept in step with the equipped armor's Armor track are host-applied watch rules on that track,
applying with stacking `stack` and removing with `fromSource`:

- Half marked (Beacon of Despair): `armor-half-enter`/`armor-half-exit` on `equipped("armor", source.id) &&
  actor.tracks.armor.max > 0 && actor.tracks.armor.marked * 2 >= actor.tracks.armor.max`.
- Full, held while full (Reinforced): `armor-full-held-enter`/`-exit` on the same with `marked >= max`.
- Full, until unequipped (Last Bastion): `armor-full-enter` (the same `enter`, rule condition `!hasEffect(<name>)`, so ending the
  effect while the track stays full does not recreate it) and `armor-full-exit` on `equipped("armor", source.id)` (the effect goes
  with its armor).

The rules react to the transition: a player's manual removal of a half or held effect sticks until the state is left and entered
again. Armor that reacts to Hope or to Armor clears uses literal track changes in host-applied watch rules
([literal track changes](#watch-conditions-cast-bound-claims-and-effect-state)) and the `armor.cleared` event ([`armor.cleared`](#armor-clears-ally-damage-offers-and-roll-records)).

**`counterMax {source, counter, max}`.** While its source is active, the counter `counter` of the source whose legacy usage key is
`source` allows at least `max` uses. It applies from any active source (armor, weapons, cards, items, effects). Readers: the
runtime's `use` step and `counterView` (`counterOverride(ctx, source, counter)`, over the context's active sources;
`RuntimeSource.legacyKey` names a source) and the host (`PassiveStatFold.counterOverride` over the stored active sources, and
`SourceAutomation.V2.counterMaximum`). The host batch takes the browser's `use.max`, which already includes it. `source` keys are
`feat:`/`card:`/`weapon:`/`armor:`/`item:<name>`, values whole numbers from 1.

**Effect consequences: `effect.expired`.** When the lifecycle ends an effect (an `ends` entry or `while`, browser
`endEffects`/`settleEffects`, host `EffectLifecycle.end`/`settle`; cause `"lifecycle"`) or a rest ends it by its duration (browser
`applyRest` through `expireForRest`; cause `"duration"`), each `effect.expired` event rule of the effect's own automation whose
condition holds (in the effect's scope, `event.effect {key, kind, cause}`) is applied by the lifecycle itself, before the effect is
removed. Its steps may only be (validator code `context`, `isExpiryConsequence`): `change` without `target`/`as`, with a literal
amount or `"all"`, of `hp`, `stress` or `armor` marks (`mark`, `clear`, `set`, capped by the slots), of Hope (`gain`, `clear`,
`set`), or of a shared pool the effect declares or binds (`set`, `gain`, `clear`, `mark`; never below 0); and `report` without
values. Report lines are posted: on the roll card (host `afterRoll`, instead of the plain "ended" line), the damage report, the rest
report, with a saved change on the host (`HostEffectLifecycle.afterChange` returns them, prefixed with the character's name, and
`normalizeDeathChanges` adds them to its reports, which a host batch posts with its own message and a sheet save posts as an
"Effect ended" message), or, for the browser's own settling (`syncEffectDependencies`), as an "Effect ended" action report the
sheet view posts (`queueLifecycleReports`/`takeLifecycleReports`). A consequence of an effect a batch's settling ends is posted with
that batch's message, not on the roll card. Scene and session ends do not produce `effect.expired`.

For example Wild Surge (a pool that marks a Stress and empties when it passes 6 on any roll and on a rest, then ends) is
`while: resources[<pool>] <= 6` (joined with its token-resource part) plus the write-bound pool and two rules: `surge-exceeded`
(cause `lifecycle` and the pool above 6) and `surge-rest` (cause `duration`), each reporting its line, marking a Stress and setting
the pool to 0.

**`hasPool(id)`.** True when an active source defines the character pool `id`: a resource definition (`resourceDefinitions`) or an
active shared pool (`groupMembers` in runtime/, `PassiveStatFold.poolKeys` on the host). A step that applies a fallback effect when
no active source defines its resource is `branch hasPool("<resource>")` with the step in `then` and an `applyEffect` of the
fallback in `else`.

### Effect groups and element choice

**`Effect.group`.** An effect may name a group (an ID). Applying it first removes every other effect of that group the holder
carries, whatever its key or source, except DM-managed ones; then its `stacking` applies. The runtime reads the group from the actor
snapshot (`ActorSnapshot.effects[].group`, `sheetActor` in dispatch.ts) and emits each removal as a `removeEffect` operation
(`reason: "replaced"`) before the `applyEffect`. The host stores the group on the instance (it is part of the definition,
`AutomationBatch.validateEffect`, an ID) and refuses an `applyEffect` while a non-DM-managed member of its group is still held (409,
stale), as for `replaceKey`; a host watch rule's `applyEffect` removes the group first (`EffectLifecycle.removeGroup`). Checked by the
shared fixture `effect-group-parity.json` (`effect-groups-and-element-choice.test.ts`, `EffectGroupParityTest` on the host).

**Element choice.** A class or subclass feature that lets the character choose an element (for example the Elementalist) has a
passive rule `element-choice` declaring the optional enum state `element` (each element an ID, no duplicates, at least one), and the
state field `{state: "element", label: "Element", once: true}`: the sheet offers a select on the feature until a choice is made, then
the line "Element: X". The state is the reserved legacy slot of the sheet's `element` (see
[Persisted automation state](#persisted-automation-state)), so a saved choice seeds it. The creation wizard (the Mancer's "Choose
your element" step) and its validation read the choices through `elementChoices` (rules.ts): the enum of a source's passive state
`element`. The host reads the state as an optional enum (`PassiveStatFold`) and accepts a state write of one of the values
(`ElementChoiceStateTest`). The field follows the source's actions on its row; a choice made on the sheet is saved in the source's
state, not in the sheet's `element` field.

Channels, channel benefits, auras and Menacing Reach are described under
[Effect tags and weapon expressions](#effect-tags-and-weapon-expressions); Channel Raw Power under
[Card vaulting](#card-vaulting); effect-granted features under [Transformations](#transformations).

### Effect tags and weapon expressions

Effects may carry tags, read by the expression `hasEffectTag(tag)`; the expressions `weaponName(slot)`/`weaponRange(slot)` read the
active weapons; effect text may hold `{param}` placeholders. Druid channels, channel benefits and auras, and Warlock Menacing Reach
are built from them.

**`Effect.tags`.** An effect may carry 1-16 distinct tags, each an ID or two IDs joined by `:` (`channel:Fire`; JSON Schema
`effectTag`). The runtime keeps them on the holder's effect (the snapshot's `effects[].tags`, so an effect applied earlier in the run
counts), the host batch (see [Host batch transactions](#host-batch-transactions)) stores them on the instance
(`AutomationBatch.validateEffect`, 400 for a malformed or duplicate tag) and a host watch rule's `applyEffect` copies them.
`hasEffectTag(tag)` (boolean; a string argument) is true while the actor holds an effect carrying the tag, DM-managed ones included:
the runtime answers it from the staged actor effects, `dispatch.ts`'s queries and the host's `SheetQueries.hasEffectTag` from the
sheet, all through one derivation (`effectTags` in evaluate.ts, `SheetQueries.effectTags`; the actor snapshot carries each held
instance's derived tags, so a run reads them as the committed sheet does). An instance carries its stored `tags` only; an effect
without `tags` carries none, whatever its name. It is in the host evaluation subset; shared cases in `evaluation-conformance.json`
(the `druid` sheet) and `validation-conformance.json`.

**`weaponName(slot)`, `weaponRange(slot)`.** The name and saved range text (not normalized) of the active weapon in the slot, found as
`weaponDie` finds it (an effect's replacement weapon counts), as `optional string`, absent while the slot is empty. The slot is a
literal `"primary"` or `"secondary"`. Host evaluation subset (`SheetQueries.weaponName`/`weaponRange`; a non-string name or range is
a `value` error there).

**`{param}` effect text.** When an effect has `bindings`, `{name}` placeholders in its `text` name bindings (validator code `text`,
"Missing effect binding", for an unknown one; a substituted binding must be a number, string or boolean, code `type`) and the runtime
fills them as the effect is applied (`formatText`; `{{` and `}}` are literal braces), so the holder stores the filled text and the
binding values stay in `params`. Without `bindings` the text is literal.

**Channel.** A channel action's steps apply an effect of group `channel` (see
[Effect groups and element choice](#effect-groups-and-element-choice)) that carries the tags `channel` and `channel:<element>`.
Each benefit of a channeled element is a rule of its own source (below).

**Channel benefits.** A class, heritage or transformation feature's benefit for element `<E>` is the host-applied watch rule
`channel-benefit` (see [Reusable extensions](#watch-rules-effect-expiry-counter-maxima-and-pool-checks)) entering on `hasEffectTag("channel:<E>")` whose
`applyEffect` applies the effect (stacking `replaceKey`) with `while: hasEffectTag("channel:<E>")` joined to its own `while`. A
benefit effect has no bindings, so its watch rule stays host-applied, not browser-run. An aura benefit is the rule `aura-benefit`,
entering on `hasEffectTag("aura") && hasEffectTag("channel:<A>")` (`<A>` the aura feature's element) and applying its effect in group
`aura` with `while: hasEffectTag("channel:<A>")`.

**Aura.** A row blocker `hasEffectTag("channel")` ("Channel an element first"), the action's use and steps, then the aura request: an
effect named after the action label (key and name), group `aura`, tag `aura`, duration `manual`, `while: hasEffectTag("channel")`.
The aura feature of the channeled element enters on the request in the same host transaction and applies its aura in group `aura`,
which removes the request (group replacement), so the holder ends with the channel and "Elemental Aura: <A>". Its aura has no `aura`
tag, so a later channel switch does not re-enter: the Fire aura ends with the Fire channel (`while`).

**Menacing Reach.** Row blockers in order: `present(weaponName("primary"))` ("Equip a primary weapon first"), a known range ("The
primary weapon has no supported range.": `Melee`, `Very Close`, `Close`, `Far`, `Very Far`, case-insensitive) and
`!hasEffect("Menacing Reach")` ("Menacing Reach is already active"). After the cost (1 Favor) and uses the action applies the manual
effect "Menacing Reach" (stacking `replaceSource`, its `source` the feature name) whose text is
`{weapon} reach: {range} (normally {normal}). Ends after a successful attack with this weapon.` with the bindings
`coalesce(weaponName("primary"), "")`, the next range (Very Far at most) and `coalesce(weaponRange("primary"), "")`, and reports the
same line (`explicitReport`: "spent 1 Favor" and the line).

**Behavior.**
- A benefit or aura watch rule reacts to the transition: a Dominion feature gained while channeling applies its benefit at once; an
  effect removed by hand while channeling stays removed until the next channel.
- The benefits are applied by the host in the action's batch, not by the browser; an offline sheet without a host applies none. The
  aura's source is the aura feature.
- Aura: the report has no "Gained Elemental Aura" line (the aura is applied by the host after the run); without an aura feature of
  the channeled element the request stays until the channel ends.
- No rule runs before a visible roll: watch rules run on saved changes only.

**Checked by.** `effect-tags-and-weapon-expressions.test.ts` (runtime, blockers and `elemental-channel-effects.json`); `ElementalChannelEffectsTest`
runs the host watch rules, the lifecycle and the batch on `elemental-channel-effects.json`.

## Damage and mitigation

### Incoming damage and mitigation

Damage resolution is code-owned: the incoming-damage dialog (`computeDamage`/`applyDamage` in `web/src/daggerheart/damage.ts`) resolves
the damage in fixed stages. A v2 source's mitigation options are its `damage.before` event rules; the resolution reads each rule's steps
as **declarations** at the stage that applies them. Nothing runs the rule through `runRule`, and nothing about it reaches the host before
the damage is applied (the applied damage is saved as a sheet change, below).

**The rule.** `{id, label, description?, texts?, condition?, trigger: {type: "event", event: "damage.before", activation?,
defaultOn?}, steps}`. `activation: "optional"` is a row the player ticks (`defaultOn` ticks it when the dialog opens);
`automatic` (the default) and `required` apply whenever the option's conditions hold. The dialog lists every v2 source's rules in rule
order at the source's place in the sheet's source order (equipped armor, weapons, features and heritage, loadout cards and their spells,
the borrowed card, items with quantity, effects). `label` and `texts` (`name`, `option`, `button`) show the row. The rule's
`condition` is read when the dialog opens, before the damage is known (it may read the character and its effects; `event.damage` is
then zero and physical): a false condition hides the row.

**`event.damage`** is `{amount, severity, markedHp, type}` (the `damage.before`/`damage.after` scope): `amount` is the damage
entered, `type` `physical` or `magic`; `severity` is 0; `markedHp` is the HP the damage marks before replacements while costs are
evaluated and 0 elsewhere.

**Steps, in the order the resolution reads them:**

| Step | Stage and meaning |
|---|---|
| `use {counter}` | Availability, before the damage is computed: an exhausted counter blocks the row with "No uses left …"; each applied option spends one use (`source` is the source's own counter). Uses are saved in the source's v2 state, not the sheet's `usage`. |
| `require {when, unavailable}` | Availability: false shows `unavailable` (`{source}` is the source's name) as the row's blocker. It sees `event.damage.type` and `amount`. |
| `spend {resource, amount}` | Costs, paid when the damage is applied, summed with every other option's and checked together ("Not enough Hope", "Not enough <pool label>"…). `event.damage.markedHp` is the HP the damage marks. A pool no active source defines blocks the row ("Resource unavailable: <id>"). |
| `damageGate {gate}` | Stage conditions the resolution checks at their stage (the option is inactive with the gate's reason otherwise): `severity` (with `severity: [minor…massive]`, the incoming severity after damage reductions; such an option takes no part in the damage reductions), `armorMarked`, `lastArmor`, `lastHp`, `markingHp`, `minMarkedHp` (with `amount`), `avoidsAll`, `finalSevere`, `noArmorSlot`. |
| `adjustDamage {operation, amount?}` | The arithmetic: `double`, `halve`, `reduce` (damage reductions; resistance never stacks), `thresholds`, `negate`, `blockArmor` (`armorBlocked`), `armorSlots`/`anyArmorSlots`, `armorSeverity`, `saveArmor`, `severity`, `hp` (before the HP cap), `markedHp` (after it), `replaceHp`, and `armorCost {resource, amount}` (charged per Armor Slot the damage marks). A rule declares each adjustment, gate or HP change at most once (a visible problem otherwise). |

The resolution also reads `damageDice` and applies the consequence steps of
[Stored rolls and effect-coupled mitigation](#stored-rolls-and-effect-coupled-mitigation); any other step type (or one of
those it cannot apply) makes the option's row show the problem instead of being skipped. Amounts may be expressions (source scope plus
`event`); a value that cannot be evaluated makes the option inactive with the problem, and a v2 source the sheet cannot run (no instance
ID, invalid automation or state) still lists one row whose blocker says so. Neither is silently dropped.

**Effect-held options and preserved effects.** An effect's own mitigation options (for example Last Bastion's) are the effect's own
`damage.before` rules, which `availableMitigations` reads from a v2 effect instance's `automation`. An effect that a mitigation option
keeps alive carries the option's `presentation.optionId` on its own mitigation rule; `applyDamage` passes the applied options' tags
(`option:effect:<instance id>:<option>`) as `rollTags` to its `damage.after`/`hp.marked` `endEffects` calls, and the effect's end names
the option in `unlessOption` ([Effect lifecycle](#effect-lifecycle)).

**Interface.**

- Browser: `web/src/daggerheart/damage-mitigation.ts` (`mitigationScope`, `sourceMitigations`, `mitigationOption`, `mitigationCosts`,
  `mitigationUses`, `mitigationRuleBlocker`, `spendMitigationUse`, `mitigationPoolLabel`) feeds `AvailableMitigation.v2`; `computeDamage`
  re-reads a v2 option against the damage (`mitigationOption`) and its costs against `markedHp` (`mitigationCosts`), `damageBlocker`
  counts v2 uses per counter, `applyDamage` spends them in the source's saved state (`automationState`), and `mitigationCostText` names
  v2-only pools by their declared label. The runtime's synchronous `ruleValue` and `counterUses` (runtime/) evaluate a rule value and
  read a counter for such declaration readers. The applied damage is saved like any other local sheet change: no batch, no host round
  trip.
- Host: the incoming-damage request the dialog sends for options the host settles itself (`resolveBoneValorDamage`: Fear, Rise Up,
  Unyielding Armor, Zone of Protection) names every applied option `{key, id}`; for a v2 source the `id` is the rule ID, and the host
  reads the rule through the [host automation accessor](#host-automation-accessor) (`SourceAutomation`, validated) as the option shape
  its damage code applies (`MitigationRules.legacyOption`: `passive`, the `when` gates, `cost`, `armorCost`, `finalSevere`,
  `insteadOfArmor`). Its cost amounts must be whole numbers or `event.damage.markedHp`; another value is refused with "This mitigation
  uses a value the host cannot apply.". v2 uses are not counted on the host (the saved sheet carries the source's counter; cheating is
  out of scope).

**Tests.** `mitigation-framework.test.ts` resolves every mitigation field over randomized damage, sheets and selections (arithmetic,
thresholds, Armor Slot use, costs, uses, blockers, order, report), finds a mitigation source in every slot of the sheet, lists v2 options
in the sheet's source order and reports a mitigation that cannot be read; `damage-view.test.ts` checks the dialog's rows and applied
report; `MitigationRulesTest` the host's reading of v2 rules.

### Stored rolls and effect-coupled mitigation

These steps extend the declarations of [Incoming damage and mitigation](#incoming-damage-and-mitigation): the resolution reads a
`damage.before` rule's steps itself, nothing runs it through `runRule`, and nothing reaches the host before the damage is applied. For
example Galapa, Harrowbone Armor, Circle-Forged Dreadplate, Resonant Harness, Primal Origin's mastery, Syndicate's mastery, Shrug It
Off, Lightning Scarab, Witherroot Charm and the Werewolf use them.

**Dice.** `damageDice {dice, success?, each?, as?}` (only in a `damage.before` rule, once per rule; `each` requires `success`) is
a mitigation roll: the resolution rolls the dice at their stage (`computeDamage` `hits`, one `1dS` per die, kept per option in the
dialog's dice and shown there). Without `success` their total is a damage reduction beside the `reduce` adjustments; with it each die
at or above `success` is a hit, and the rule's `severity`, `hp`/`markedHp` and `saveArmor` amounts are multiplied by the hits (`each`)
or by 1 when any die hits. `dice.count` is read at the stage with `event.damage.markedHp` set to the HP that stage counts (the final
severity for `hp`, the capped HP for `markedHp`, 0 in the reductions). A bonus is not read (a visible problem). `as` binds the dice the
resolution counted (a roll value; no dice when it rolled none) for the consequences.

**Consequences**, applied by `applyDamage` after the damage (`applyMitigationConsequences` in `damage-mitigation.ts`), in step order;
each later step sees the sheet as the earlier ones left it. `event.damage` is then the resolved damage: `amount` the damage entered,
`severity` the final severity (0 when negated), `markedHp` the HP the damage marked, and `type`.

| Step | Applied as |
|---|---|
| `applyEffect {effect}` (no `target`) | The stored instance `AutomationBatch.apply` builds (the definition without `duration`/`bindings`, `id`, `until`, `source` = the source's name, `sourceKey`, `params` from the bindings, whose placeholders fill the text), after removing what its `group` and `stacking` replace (DM-managed and permanent effects stay); no applying actor ID. The applied effect is a v2 instance (`key`, `sourceKey`, `params`). |
| `removeEffect {key, fromSource?}` (no `target`) | Removes the character's non-DM-managed, non-permanent effects with that key (an effect without a key by name). |
| `change {resource: {resource}, operation: "gain", amount}` | Adds a whole, nonnegative amount to a character pool the source declares (`pool`) without a maximum; any other pool is a problem. |
| `roll {dice, as}` | Rolls with the dialog's dice and binds the roll value. A roll of several dice rolls one die at a time. |
| `report {text, values}` | A damage-report line, formatted as the `report` step formats it (results of earlier `damageDice`/`roll` steps in scope). |

Before the Apply button is enabled, the dialog applies the consequences of the selected options to a copy of the sheet; a value
that cannot be evaluated is the dialog's error, so a failing consequence never applies half of a damage. The runtime helpers are
`ruleValue` (with `results`), `ruleBindings`, `ruleReport` and `plainRoll` (runtime/). The consequences of an option run as one block,
in step order; the steps of [the other mitigation options](#mitigation-dialog-controls-declarations-and-consequences) (tokens, Stress, Patron Dice...) are
steps of the same block.

**Removed effects keep DM-managed and permanent ones.** A `removeEffect` consequence keeps DM-managed and permanent effects of that
key. This is required, not only consistent with [ended effects](#ended-effects-effect-toggles-and-fear): the damage is saved as a
player sheet save, which the host refuses when it removes a DM-managed effect (`DmEffectProtection`, see
[DM custom effects](#dm-custom-effects): "Only the DM can remove this effect."), so removing one would make the whole damage save
fail; a permanent effect is removed only in sheet edit mode
([Special card actions and permanent effects](#special-card-actions-and-permanent-effects)).

**Common option patterns.**
- An option shown only while an effect is active: rule `condition` `hasEffect("name")` (the row is hidden otherwise) and a `require`
  with "Required effect is no longer active" for an effect that ended after the rows were listed.
- An option unavailable while an effect is active: a leading `require !hasEffect("name")` with "Effect is already active".
- Dice counted per marked HP: `damageDice` after the stage gates with `count` `event.damage.markedHp`.
- An option that applies an effect: `applyEffect` of the effect with stacking `replaceKey`.
- Stored damage: `change gain event.damage.amount` on a pool the same automation declares without `max`, and the line "<label>: stored
  {stored} damage ({total} total).".
- An option that ends an effect: `removeEffect` of that key, after the stored values.
- A follow-up roll: `roll {dice, as: "followUp"}` and the line "<label>: rolled {total} (<text>)", last.

Stored rolls kept in an effect's `params` and the `effectParam` expression are described in
[the remaining mitigation rows](#stored-rolls-stored-damage-and-effect-instance-bindings).

**Host.** The host's incoming-damage path settles Fear, Rise Up, Unyielding Armor and Zone of Protection only, so
`MitigationRules.legacyOption` ignores the consequence steps and returns the same option shape; `MitigationRulesTest` pins that. The
browser's applied sheet, effects included, is what the host stores.

**Roll triggers claimed through the batch.** An after-roll rule such as Wolf Form's "mark Stress" trigger (`trigger-hope-stress`) is
claimed through the [per-roll claims](#per-roll-claims-and-audiences) batch: Stress is paid once and a duplicate claim is refused.
Its condition (Wolf Form held, Hope or critical) is checked where the chat button is offered; the host does not re-check v2 after-roll
conditions.

**Tests.** `mitigation-stored-rolls-and-effects.test.ts` resolves every option field over randomized damage, sheets, held effects, dice
and selections (arithmetic, the dice kept and shown, blockers, costs, applied, stored and ended effects, pools, derived stats and the
report), offers an applied effect's roll options on the next roll, binds the dice for the consequences (`damageDice` `as`), keeps a
DM-managed or permanent effect an ended effect names, lists a step the resolution cannot read as the option's problem, and shows a
consequence that cannot be evaluated before anything is applied. `transformations.test.ts` checks where the Wolf Form trigger is offered.

### Mitigation dialog controls, declarations and consequences

These steps extend the declarations of [incoming damage and mitigation](#incoming-damage-and-mitigation) and the consequences of
[stored rolls and effect-coupled mitigation](#stored-rolls-and-effect-coupled-mitigation). The damage resolution reads a
`damage.before` rule's steps itself, nothing runs it through `runRule`, and nothing reaches the host before the damage is applied (the
Fear, Stress and hidden roll the host settles are read from the committed request).

**Dialog controls** (inline controls, which must precede every other step of the rule; the incoming-damage dialog renders them as
the roll dialog renders those of a before-roll rule, and the validators accept `inline` in a `damage.before` rule):

| Step | Meaning |
|---|---|
| `requestAmount {prompt, min: 1, max, as, inline, costSuffix?}` | The player picks 1 to `max` uses (also capped by what the costs allow). The rule's costs (`spend`) and reductions scale with the amount, the host multiplies the costs, and a dice count reads it as `results.<as>`; the catalog entries use `prompt` "How many to spend", `max` 20, `costSuffix` " each". |
| `choose {prompt, options, min: 1, max: 1, as, inline: {default?, ariaLabel?}}` | A select offering the options, defaulted by `inline.default` (a string expression read when the dialog opens). One selection (`DamageInput.recovery`, which the host also reads) serves every applied rule that offers one; the consequences read `results.<as>` (a one-item list). |

**Declarations** the resolution reads at their stages:

| Step | Meaning and stage |
|---|---|
| `damageGate marksHp` | The option is dropped ("Requires marking at least one HP") when the damage marks no HP after replacements. Stress-clearing and Patron Dice options declare it; it differs from `markingHp`, which reads the HP before replacements. |
| `adjustDamage markStress {amount}` | Stress marked with the damage, paid with the costs; Stress that cannot be marked marks HP instead (Bulky). 0 or less is a no-op. |
| `damageDice {hidden}`, `{post}` | `hidden`: the dialog shows no faces and the host rolls the dice when the damage commits; the host rolls only Proficiency d6 dice with success 6 beside `saveArmor` 1 (see **Host** below). `post`: after the damage the dialog posts the counted dice's total to the chat. |
| `changeFear {operation: gain, amount}` | The browser only declares it; the dialog commits through the host, which grants the Fear with the damage and reports it. |
| `consumeItem {amount: 1}` | The row is blocked with "None left" without an item with quantity (checked after the uses), and one item is removed when the damage is applied. It is declared by an inventory source (`items`, `consumables`). |
| `require` with `loadoutCount(domain) >= min` | The first blocker: "Requires more matching domain cards in the active loadout". |

**Consequences** applied by `applyDamage` after the damage, in step order, besides those of
[stored rolls and effect-coupled mitigation](#stored-rolls-and-effect-coupled-mitigation): `change` of the Hope track (`gain`,
capped at the Hope slots) or the Stress track (`clear`, at most the marked Stress), or of a character pool the source declares (`gain`
clamped by its `max`, `clear`, `amount: "all"` allowed for a clear); `as` binds the amount that changed. `branch` (a `then`/`else` of
consequences), `forEach` that only collects values (no body steps, `as` required) and the `damageDice` binding (`as`, with
`contains(results.<as>.faces, n)`). `event.damage.markedHp` is the HP the damage marks **after replacements** in the consequence scope,
as the `damage.after` event reads it. In reports, `{source}` is the name of the rule's source unless the step gives a value of that name
(validators and runtime). A `report`, `change` or `roll` step the resolution cannot apply is the option's problem.

The mitigation mechanics of the option shape the host reads are written as these rule forms:

| Mechanic (option field) | v2 rule form |
|---|---|
| Destroy a pool at its maximum die (`destroyResourceOnMax: pool`) | a `branch` on `contains(results.dice.faces, <sides>)` (the `damageDice` binds `dice`) around `change clear all` and the line "<label>: maximum Ward Die result; the trinket is destroyed after reducing this damage."; nothing happens without a roll. The pool is one of the automation's own resources without a group. |
| Gain tokens (`gainTokens {resource, perHp?, amount?}`) | a `branch` on `event.damage.markedHp > 0` around `change gain` (`amount`, else `markedHp * perHp`) and "{source}: gained {tokens} <pool label>."; whole amounts from 0 to 1000, the same pool rule. |
| Clear Stress (`clearStress: n`) | the `marksHp` gate, `change clear` of the Stress track and "{source}: cleared {cleared} Stress."; the host reads `clearStress`. 0 is a no-op. |
| Patron Dice vengeance (`patronDice: "vengeance"`) | the `marksHp` gate, a `roll` of `event.damage.markedHp` dice (a d8 from level 5), two collect-only `forEach` steps (the faces, the 4+ results) and the line "Deadly Vengeance: rolled ...". |
| Reflect HP (`reflectHp`) | the line "Eye for an Eye: the adversary within Melee range marks {hp} HP." |
| Recovery choice (`recoveryChoice`) | the `choose` control (default Hope unless the Hope track is full) and a `branch` clearing 1 Stress ("Not Done Yet: cleared {amount} Stress.") or gaining 1 Hope ("Not Done Yet: gained {amount} Hope."). |
| Gain Hope (`gainHope: n`) | `change gain` of Hope and "<label>: gained {gained} Hope."; the host reads `gainHope`. |
| Report (`report`) | a `report` step "<label>: <text>" (nothing for an empty text). |
| `giveFear`, `markStress`, `hiddenRoll`, `reportRoll`, `quantity`, `consumeItem`, `loadoutDomain` | the controls and declarations above. 0 amounts are no-ops; amounts are whole and not negative. |
| Zone of Protection (`protectionZone`) | No mitigation step expresses it: the shared Zone of Protection value of every ally is advanced on the host, and only host-generated effects carry the field (no catalog source does). |

**Host.** `MitigationRules.legacyOption` reads, besides the fields of
[incoming damage and mitigation](#incoming-damage-and-mitigation), what the host's `resolveBoneValorDamage` settles itself: `quantity`
(`requestAmount`), `giveFear` (`changeFear gain`), `clearStress` and `gainHope` (a top-level `change` of the Stress track clearing or the
Hope track gaining a whole number), `markStress`, `recoveryChoice` (`choose`; the Hope and Stress changes inside its branches are the
field's) and `hiddenRoll` (`damageDice hidden`). A `change` of Hope or Stress it cannot mirror (an expression amount, another operation,
one inside a branch of a rule without `choose`) or a Fear it cannot grant is refused with "This mitigation uses a value the host cannot
apply.", since the host recomputes Stress and Hope and would drop it silently. The dialog commits through the host when an applied
option gives Fear, hides its roll or clears Stress. The host also refuses a shape it cannot mirror instead of resolving it wrongly:
hidden dice other than Proficiency d6 with success 6 beside `saveArmor 1`, a `choose` whose options are not `hope` and `stress` or whose
branches change Hope or Stress by other than 1, and a Stress clear without the `marksHp` gate (the host clears Stress only when HP is
marked).

A companion's attack is a weapon of a posted roll (`event.roll.weaponName`/`weaponRange`) only while the companion is available, so
Pummeljoy's critical Melee reward applies to an available companion's Melee attack (`companion-melee-reward.test.ts`: available Melee,
unavailable and out of range). The host does not re-check a v2 claim's condition.

**Tests.** `mitigation-option-fields.test.ts` resolves every field (in combinations resolved at different stages, with random pools,
quantities, recovery choices, items and loadouts) and the catalog options through `computeDamage`/`applyDamage`: the arithmetic, dice,
blockers, costs, pools, Hope, Stress, items and the report; `damage-view-quantity-recovery.test.ts` covers the dialog (quantity,
recovery, host commit, posted roll); `MitigationRulesTest` and `OnlineServerFeaturesTest` the host.

### Entry-level mitigation and dice pools

These forms build on the declarations of [incoming damage and mitigation](#incoming-damage-and-mitigation) and the consequences of
[stored rolls and effect-coupled mitigation](#stored-rolls-and-effect-coupled-mitigation) and
[the mitigation dialog controls](#mitigation-dialog-controls-declarations-and-consequences): the damage resolution reads a `damage.before` rule's steps itself,
nothing runs it through `runRule`, and nothing reaches the host before the damage is applied.

**Effect options.** An effect's mitigation options are its own `damage.before` rules (`mitigation-<id>`). The dialog reads them from a
held v2 instance's `automation` (`availableMitigations`, `effect:<instance id>` sources); the host reads them through the
[host automation accessor](#host-automation-accessor) in its incoming-damage path (`MitigationRules.legacyOption`, category classes),
as for any other mitigation rule.

**Options that keep their effect.** An option of the effect itself can keep the effect from the end beside which it is declared:

| Effect end | Option rule |
|---|---|
| The effect ends when HP is marked (`hp.marked` end) | the rule gets `presentation.optionId: <option id>` and `damageGate preserveOnHp` (dropped with "No HP will be marked; the effect is already maintained" when the damage marks no HP); the effect's `hp.marked` end gets `unlessOption: <option id>` |
| The effect ends after incoming damage (`damage.after` end) | `presentation.optionId` and `damageGate preserveOnDamage` ("No damage is being taken; the effect is already maintained" when no damage is taken or it is negated); the `damage.after` end gets `unlessOption` |

`applyDamage` passes the applied options of v2 effects that carry `presentation.optionId` as the events' option tags
(`option:effect:<instance id>:<option>`, `rollTags`) to its `damage.after` and `hp.marked` `endEffects` calls, as a roll's selected
options are for its events. The validators (TS and Java, conformance fixtures) allow `presentation.optionId` (alone) on a `damage.before`
rule and let an end on `damage.after` or `hp.marked` name such a rule in `unlessOption`; any other end names a before-roll option. The
host reads neither gate (the browser keeps the effect in the sheet it commits).

**Damage rewards.** A domain card's damage reward is an automatic `damage.after` rule `damage-reward-<n>`. Its condition is the gate:
`event.damage.markedHp >= max(1, minHp)`, `loadoutCount(<domain>) >= <min>` for a loadout domain requirement, and
`event.damage.armorMarked == 0` for a reward that requires no Armor Slot marked. Its steps are `change gain hope` with "{source}: gained
{gained} Hope." and `change clear armor` with "{source}: cleared {cleared} Armor Slot{plural}.". The `damage.after` event scope has
`armorMarked`: the Armor Slots the damage and its costs marked; the browser's effect lifecycle event carries it too. A `damage.after`
rule is valid only in a domain card (code `context`, "A damage.after rule runs only from a domain card"), since the damage resolution
applies the rules of active loadout cards: `applyDamage` runs them after the costs and before the options' consequences, in card order
(`applyDamageRules` in `damage-mitigation.ts`), with the consequence executor, whose Armor clear applies the equipped armor's
Overflowing (`overflowHope`, as every Armor clear) and reports its line after the rule's lines. A rule that cannot be applied changes
nothing and adds a report line naming the problem. On the host, the incoming-damage path (`resolveBoneValorDamage`, which recomputes
Hope) evaluates a v2 card's `damage.after` conditions with the committed damage (`PassiveStatFold.eventCondition`; `armorMarked` is the
committed Armor Slots) and reads their Hope gain and Armor clear (`MitigationRules.damageReward`); any other step, an optional rule or a
condition it cannot evaluate is refused with "This mitigation uses a value the host cannot apply.".

**Unarmored base (`unarmoredBase`).** A code-owned declaration `unarmoredBase {score, trait, thresholdsByTier}` (`thresholdsByTier`
maps tiers "1".."4" to `[major, severe]`, major at most severe) directly in an unconditional passive rule of a domain card, at most one
per source (code `context`/`duplicate`/`bounds`). Without equipped armor, the first active loadout card that declares one sets the base
Armor Score (`score` plus the trait) and the base thresholds of the character's tier, read by the browser's `derivedStat` and
`statBreakdown` and the host's `BrowserStatRules`.

**The maintenance receipt.** `applyDamage` raises the `hpMaintenance` receipt of a v2 effect its own `preserveOnHp` option kept while
the damage marked HP. The host's `hp.marked` of the saved change (`HostEffectLifecycle`) passes the effect's `unlessOption` as an option
tag when the receipt rose by 1 against the previous sheet (`WitchEffects.maintenancePaid`), so Night's Glamour is kept when another
option of the same damage cleared the Stress its maintenance paid (`HostEffectLifecycleTest`).

**Host and browser reads.** The host reads a reward's "no Armor Slot marked" gate (`event.damage.armorMarked`) as the committed Armor
Slots the damage marked, while the browser also counts Armor Slot costs. An effect's `damage.after` rule or `unarmoredBase` would never
run, so both validators reject them inside an effect (code `context`, the shared conformance fixtures); the host skips an inactive
card's rewards as the browser does.

**Tests.** `effect-mitigation.test.ts` resolves the effects with mitigation (held as the v2 instance the host batch builds) through
`computeDamage`/`applyDamage` over randomized damage, sheets and selections, several hits in a row (options, blockers, arithmetic, kept
and ended effects, report, sheet); Blood-Touched and Valor-Touched with random loadouts, Armor Slot costs and Overflowing armor; Bare
Bones' derived stats and breakdown with and without armor. `MitigationRulesTest` covers the host.

Stored rolls, stored halved damage and effects that end when no HP is marked are described under
[stored rolls, stored damage and effect-instance bindings](#stored-rolls-stored-damage-and-effect-instance-bindings); dice pools under
[dice pools](#dice-pools).

### Stored rolls, stored damage and effect-instance bindings

These forms build on the mitigation declarations and consequences of the preceding sections
([incoming damage and mitigation](#incoming-damage-and-mitigation),
[stored rolls and effect-coupled mitigation](#stored-rolls-and-effect-coupled-mitigation),
[the mitigation dialog controls](#mitigation-dialog-controls-declarations-and-consequences) and
[entry-level mitigation](#entry-level-mitigation-and-dice-pools)), with two reusable extensions: typed effect-instance bindings and
the `effectParam` expression.

**Typed effect-instance bindings.** A held v2 effect instance's automation is validated with its saved bindings typed as `params`
(`ValidationOptions.params`, scalar types `number`, `string`, `boolean` by name; the browser's `validationProblem` in dispatch.ts types
them from the instance's saved `params` as `effectParams` reads them, the host's `SourceAutomation.validate(category, name, params)`
with `SourceAutomation.paramTypes`, used by `PassiveStatFold`, the batch's effect source and `MoveValidator`). Every source automation
of the validated catalog reads them; the validation conformance cases pass `options.params`. A held instance whose rules read `params`
(an effect with bindings) is therefore a valid source.

**`effectParam(key, name, default)`** (expression.ts, evaluate.ts, the host's `Expressions`/`HostEvaluator`, in the host subset): the
saved binding `name` (a literal binding name) of the first held effect with the key (its name without one, as `hasEffect`), when it is
a scalar of the default's type; otherwise the default (no such effect, no such binding, another type). The type is the default's
scalar type (`number`, `string` or `boolean`; anything else is code `expression`, and a non-scalar default at runtime `value`). Sheet
query `effectParam` (`CharacterQueries`, host `SheetQueries`); the runtime answers it from the staged effects, whose snapshots carry
`params` (an effect applied earlier in the run carries its evaluated bindings).

**`event.damage.markedHpWithout`** (the `damage.before` scope only, both validators): in a mitigation's consequences, the HP the damage
would mark after replacements without this option, with the other applied options and the same dice (a counterfactual
`computeDamage`), and 0 for a negated damage; 0 before the damage is resolved and when the rule does not read it (damage.ts computes it
only for a rule that reads it, on the sheet before the damage is applied).

| Mechanic | v2 rule form |
|---|---|
| Store a roll for the next magic damage roll (Sparkleweave's Capacitor) | the `damageDice` binds `dice`; a `branch` on `results.dice.total > 0` around the line "<name>: stored +{stored} for your next magic damage roll." and `applyEffect` of the stored effect with binding `stored = results.dice.total`. Each of that effect's roll options with the ID `stored` takes its value from `params.stored`, and the effect's text ends with " Stored: +{stored}." (braces doubled in the literal text). |
| Store halved damage for the next damage roll (Claws of Yifang's Channeling) | beside a `halve` reduction, a `branch` on a positive total (`max(0, floor(amount) - ceil(floor(amount) / 2)) + effectParam(<name>, "stored", 0)`) around the line "<name>: stored {amount} damage ({total} total) for the next damage roll with {source}." (read before the replacing effect is applied) and `applyEffect` with binding `stored` = the total; the effect's text ends with " Stored: {stored} damage.". |
| End an effect when the option prevented all HP marking (Shield Aura) | a `branch` on `event.damage.markedHp == 0 && event.damage.markedHpWithout > 0` around `removeEffect` of that key. |

A stored effect is a v2 instance whose stored value is its saved binding `stored`. `removeEffect` in a consequence leaves DM-managed and
permanent effects (see [stored rolls and effect-coupled mitigation](#stored-rolls-and-effect-coupled-mitigation)).

**DM mitigation presets.** `mitigationRuleBlocker` does not block mitigation, so the DM dialog creates an effect with a mitigation
preset as a v2 effect ([DM custom effects](#dm-custom-effects)). A preset spends no DM use.

**Tests.** `mitigation-stored-damage.test.ts` resolves these forms (randomized damage, sheets, held effects, dice and selections, four
hits in a row so stored values accumulate) and Sparkleweave, Claws of Yifang and Shield Aura's held effect through
`computeDamage`/`applyDamage`: arithmetic, dice, blockers, costs, report, stored values, texts, kept and ended effects, and that the
stored instance is a runnable v2 source; the stored Capacitor value is offered on the next magic damage roll as a roll option.
Validation and evaluation conformance cases (TS and Java) cover `markedHpWithout`, typed `params` and `effectParam`. The host reads
none of the stored or ended fields (the browser's applied sheet is what the host stores): `MitigationRulesTest` checks the host's read
of these options and validates the stored effects with and without their bindings.

## Entities, cards and linked characters

### Entities

The generic v2 entity interface underlies beastforms, companions, Copycat, card vaulting and mutagens, and Summoner entities use it
with **primitives, not a registered handler**. There are two kinds of entity, and a source may use either:

- **Counted entities** live in a resource pool: the pool's value is how many the character holds. Every reader of the pool
  (costs, `requiresResource`/`resources.<id>` conditions, `@<pool>` values, group limits) keeps its meaning. The Summoner circles
  are counted entities: the circles are character pools, and no legacy shape fills `entities`.
- **Individual entities** are records in the source's saved `entities` (`createEntity`, `selectEntities`, `updateEntity`,
  `removeEntity`, see [Persisted automation state](#persisted-automation-state)), each with an ID, kind, name and declared
  stats. Use them when each entity has its own stats (a companion, a summoned creature with HP).

**`entityPool {resource, name}`** declares that this source's entities named `name` (1-240 characters) are counted in its local
resource `resource`: a resource it declares, or a pool it binds with `access: "write"` (validation code `reference`; a source
counts each resource once, code `duplicate`). A declaration: directly in an unconditional passive rule (code `context`, message
`entityPool must be directly in an unconditional passive rule`).

**`summonEntities {count, unavailable?}`** (action rules only, code `context`) adds counted entities to the entity pools of all
active sources:

1. The pools are the active sources' `entityPool` declarations (`summonPools`): the first source that counts entities in a
   pool names them and owns its reaction; a pool no active source defines is skipped; pools follow the resource order. Each
   pool shows its resource's label, the entities it holds and how many more its own maximum leaves room for (`space`). The
   group limit is that of the first pool whose resource declares `group` and `groupMax`: `total` is the group maximum, `held`
   what every member of the group holds (absent counts 0) and `room` the difference.
2. With the group full or no pool with space, the run fails with `unavailable` (default `Your Entity limit is reached`, `{source}`
   is the source's name). The sheet reports it as the row's blocker after the leading `require` steps and before an exhausted
   use or an unpayable cost (`summonUnavailable`).
3. It asks the `summonEntities` interaction (`SummonRequest {prompt (the rule label), pools, perAction, total, held, room}`,
   `null` for no group) for a whole number per pool ID, at most `floor(count)` in all. The answer is checked with these messages
   (`summonProblem`: `<label> can hold N more <name>s.`, `One summon adds at most N Entities.`, `You can hold N Entities in
   total; M more fit.`, `Enter whole numbers of Entities.`, `Choose at least one Entity to summon.`); a breach fails the run
   (code `interaction`). The sheet's dialog (`summonDialog`): title and heading the action label,
   "Summoning S of up to P this action; holding H of T in total.", one "<name> - <label> (N held)" number row per pool, the live
   problem and Cancel/Summon.
4. For each pool with a count, in pool order, the pool's own source gains its resource by the count (a `change gain`), the run
   emits the report-only operation `{type: "summonEntities", source, name, label, count}` (folded, never sent to the host),
   and every `entities.summoned` rule of that source whose condition holds runs with `event.entities {resource, count}` (the
   local resource ID and the count).

**Run parts.** The pool changes and reactions run *as the pool's source*, so a summon can touch pools only those sources may
write (Divine Manifestation's extra Hope dice). The runtime records the run's parts by source (`RuntimeResult.segments`: each
part's source, operation count and staged state after it), and `commitRuns` turns a completed run into one chained commit run
per part; the first carries the whole run's report. The pool changes and the entity reactions thus commit as runs of the sources
that count the entities, in one atomic batch. The host batch (see [Host batch transactions](#host-batch-transactions)) checks
each run's pool and state writes as its own source's (`AutomationBatch` `runs`), and `buildRequestBatch` puts every run's source in
the batch snapshot. Nothing host-bound comes before a roll: a summon requests no roll, and a rule cannot hold both a summon and a
`requestRoll` (validation code `context`, `summonEntities cannot run in a rule that requests a roll`; the runtime fails either order
too), because a requested roll's paid prefix commits one run.

**Display and reports.** The source row shows each individual entity the source holds as a read-only field beside its modes: its
name and its stats ("hp 3, armor 1"; `SourceView.entities`, `entityField`). Counted entities show as their resource. An action
report names entity changes: `summoned N <name>s (<label>)` for a summon (instead of the pool change), `added <name> (<stats>)` for
`createEntity`, `updated <name>: <stats after>` for `updateEntity` and `removed <name>` for `removeEntity` (the name as the run left
the entity, else as it was before). A mode change keeps its `entered`/`left` lines.

**Modeling pattern.** Model an entity the character holds as a counted pool when only its number matters, otherwise as an
individual entity with declared stats; react to it with rules of the source that owns it (an event rule, as `entities.summoned`),
and let a step that touches several sources' state split its run into parts rather than widening one source's write access.
Reuse fixture: "Beast Caller" in `summoned-entities.test.ts` (two local resources in a group, its own names, limit, unavailable text
and a conditional `entities.summoned` rule). `summoned-entities.test.ts` pins the summon batches (`summoned-entities-batches.json`), which
`AutomationBatchSummonTest` replays on the host, checking the resulting circles, Stress and extra Hope dice.

### Companion lifecycle

A companion (for example Beastbound's) uses **declarations and primitives, not a registered handler**, like
[entities](#entities) and [linked grants](#linked-grants-and-source-ends): the companion lifecycle is code-owned (web
`companion.ts`, host `CompanionDeclarations`), and a source configures it with data the code reads.

- **`companion {evasion, stress, maxStress, damage, range, dice, ranges, options}`** declares the companion: base Evasion, Stress
  slots and maximum, starting damage die and range, the damage-die and range ladders (1-32 distinct steps each) and up to 64 training
  options `{id, name, text, max, choose?, stat?, value?, armored?, rescue?, automation?}`. Directly in an unconditional passive rule,
  at most one per source (code `context`, `duplicate`). The first sheet feature declaring a companion is the character's companion
  source (`companionRules`). The saved companion is the sheet's `companion` record (name, animal, attack, Experiences, training
  picks, Stress, unavailable): [entity](#entities) stats are numbers only, so the record is not kept in `entities`. Option
  behaviour: `choose: "experience"` (+1 to an Experience), `choose: "attack"` (one damage-die or range step), `stat` with `value`
  (they go together, code `value`): `stress` adds Stress slots up to `maxStress` and `evasion` adds Evasion when trained, `hope` gives
  the owner `value` extra Hope slots while trained (an option counts once however often it was picked); `armored: true` lets an owner
  Armor Slot replace companion Stress (the companion page's damage dialog, `companionIntercept.armored`); `rescue: true` is the
  last-HP rescue (roll a d6 per unmarked companion Stress slot, mark them; any 6 clears the last HP). The reports name the trained
  option (`<name>: marked one owner Armor Slot instead of companion Stress.`, `<name>: <companion> rolls ...`). `automation` is a v2
  block validated in place as a source of its own (category classes): while the option is trained it runs as the source
  `<owner instance>/training:<id>` (kind `training`).
- **`companionTraining {count}`** (1-100) declares extra training picks when the source is acquired, at most one per source, in the
  same place.
- **`companionAvailable()`** is true while the character has companion rules, a companion that is not unavailable and an unmarked
  companion Stress slot; **`companionTraining(id)`** is how many saved training picks have the option ID (0 without companion rules).
  Both are sheet queries (`CharacterQueries`, host `SheetQueries`) in the host evaluation subset.
- **The `companionStress` track** (`{track: "companionStress"}`, `actor.tracks.companionStress`) is the companion's Stress (marked =
  `companion.stress.on`, max = its slots). It exists only while companion rules are declared and the companion exists; reading or
  changing it otherwise fails (`reference`, the host batch refuses "This character has no companion."). The
  [host batch](#host-batch-transactions) applies it to the sheet's `companion.stress.on`; marking the last slot sets `unavailable`.
- **`companionIntercept {armored?}`** (a `damage.before` rule only, at most one per rule) makes a
  [mitigation option](#incoming-damage-and-mitigation) the companion taking the hit: the dialog lets one intercept be selected at a
  time, and on apply the companion marks one Stress (`markCompanionDamage`); with `armored` the option's own cost marks the owner's
  Armor Slot instead and the report names the trained Armored option and the source. Its availability checks are ordinary `require`
  steps before the option's `use`.

**Host reads.** Every host reader of a companion declaration reads it through `CompanionDeclarations`: `BrowserStatRules`/
`PassiveStatFold` (trained options in `activeFeatures` and as sources), `SheetQueries` (`hasFeature`), `ChatCards` (the shared
companion weapon), `BatchResourceOps` (the `companionStress` track) and `BoneValorRules.validateDamage` (the rescue capability).
`HostActor` carries `companionStress`. An `effect` requiring the companion also ends on the host.

**Tests.** `CompanionLifecycleTest` replays the companion batches on the host (rest options, locking the companion out on its last
Stress slot, bounded `companionStress` changes that need a companion, the shared companion weapon and the rescue damage check).

### Transformations

Transformations (Wildshape and its kin) are **steps, not a registered handler**: a form declaration and a transformation step whose
family, label, forms, costs and durations are data, and the composed effect is an ordinary effect with three fields of its own (`weapon`,
`features`, `transformation`). Nothing is keyed to the Druid, Beastform or a feature name in the runtime, the sheet or the host.

**`form {group, name, tier, examples?, trait?, bonus?, evasion?, damage?, range?, advantages?, features?, evolved?, hybrid?}`** (a
declaration: directly in an unconditional passive rule, code `context`, message `form and formWaiver must be directly in an
unconditional passive rule`; a source declares a name once per family, code `duplicate`) is one form of the family `group` that the
source makes available. `evolved {maxTier, damage, trait, evasion, increaseDie?}` builds on an ordinary form of at most `maxTier` the
player picks; `hybrid {count, maxTier, advantages, features, stress}` combines `count` ordinary forms of at most `maxTier`, choosing that
many of their advantages and features, for `stress` more Stress. Each feature (`FormFeature {name, text, automation?, ends?}`) is a
nested source validated as its own automation; its `ends` are end conditions the composed effect gains while it holds the feature
(holder events only, no `unlessOption`; codes `context`).

**`formWaiver {group, forms}`** (the same declaration rule): while the source is active, a transformation of `group` into one of
`forms` does not pay its waivable Stress.

**`transform {group, label, evolution?, form?, catalog?, stress?, duration?}`** (action rules only, code `context`, `transform
requires an action rule`; `catalog` needs `form` and `evolution` excludes `form`, code `value`):

1. The forms are the `form` steps of `group` declared by the character's active sources in source order (the running source
   included), or with `catalog` those of the served class catalog (`RuntimeContext.catalogForms`: the sheet reads the class
   compendium, whose class features declare `form` steps). Without the provider the step fails `unavailable`.
2. A fixed `form` must be an ordinary form (`The class catalog has no <form> <label>.` otherwise, code `unavailable`). Otherwise the
   run asks the `transform` interaction (`TransformRequest {prompt (the rule label), label, evolution, tier, forms}`) for a
   `TransformChoice {form, base?, categories?, advantages?, features?, trait?}`: the form dialog (`chooseForm`, druid-view.ts),
   which keeps itself open with the problem when the step would refuse the choice.
3. The effect is composed by `composeForm` (transform.ts; its messages use the label, code `interaction`): key and name
   `<label>: <form>[ (<base>)]`, kind buff, `duration` (default manual), stacking `replaceKey`, `group` the family (so it replaces
   the previous form), the form's text, the passive rules `modifiers-0..n` (the trait bonus, the Evasion bonus, an evolved damage
   bonus as an automatic damage `rollModifier`, Evolution's +1 to the chosen trait), `ends` from the chosen features, and:
   - **`Effect.weapon {name, trait, damage, damageType, range, slot, hands, tier}`**: while held it replaces the holder's active
     weapons (browser `activeWeapons`, host `BrowserStatRules`, `weaponDie`/`weaponName`/`weaponRange`). The host stores it with
     `generated: "effect"` (not unequipped, no attachments, the character's own weapon in roll identity).
   - **`Effect.features [{name, text, automation?}]`** (1-32): the form's advantages feature (`<label> Advantages`, with the form's
     optional Duality advantage option) and the chosen form features. Each is a nested source `effect:<id>/feature:<index>` (kind
     `effectFeature`) counted by `activeFeatures`, `hasFeature` and the host's feature lookup. An effect an action rule of such a
     feature applies to its own character lasts only while the form does (its `while` gains `hasEffect("<form key>")`), and the
     form keeps the damage rules of the first chosen feature that has any; a feature's passive `damageRules` apply as any source's.
   - **`Effect.transformation {label}`**: the holder cannot cast domain-card spells (`Cannot cast domain spells in <label>`), the
     sheet shows the effect on its own page named `label` with `Drop <label>`, and it ends when the last Hit Point is marked (browser
     `syncEffectDependencies` and damage application, host `DruidEffects.normalize`). These readers recognize the form by
     `isTransformationEffect`.
4. The waivable `stress` is paid after the choice, unless the transformation is neither Evolution nor fixed and an active source's
   `formWaiver` covers the form; a hybrid's own Stress is always added (one `spend`). The step applies the effect and reports
   `<waiver source>: no Stress marked for this <label>.` and `Transformed into <form>[; Evolution: +1 <trait>].`, or for a fixed form
   `Transformed into <form>[ for the scene].` The sheet shows the step's `stress` as the action's cost and blocks the row while it
   cannot be paid, before the dialog, whatever the waiver. When the Stress cannot be paid after the choice the run fails with the
   runtime's generic message.

The report's cost line merges the transformation's Stress with the action's other costs; the action's own step lines (a homebrew action
with `steps`) come before it plus a `gained <form>` line. The form effect's feature cards show no source line. A form effect needs the
host to commit (Online Play), as every v2 effect.

The host checks the effect's shape only (`AutomationBatch.validateEffect`: the weapon's fields and damage dice, 1-32 features with a
name, a text and an automation object, a transformation label), as for every client-composed effect; nothing is posted before a
roll, and no host round trip precedes the dialog. Additive wire change: `OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION`
are unchanged.

**Saved state.** A form feature's usage is keyed by its name (`feat:<name>`). The saved record of a feature of an effect that is
gone moves to the next feature of that name of a transformation form (an effect with `transformation` and `group`) whose family a
`form` of the sheet's v2 sources declares with that feature (`syncAutomationState`), keeping only the slots the new feature declares,
so a form's once-per-rest action (Bird's-Eye View) stays spent when the character transforms again and records of replaced forms do
not pile up. An effect that is not such a form never takes the record. Saved records name only their source's kind and name, so the
record's own family cannot be checked.

**Tests.** `transformation-forms.test.ts` pins the batches in `transformation-forms-batches.json` and runs the reuse fixture "Elemental Form"
(its own family, label, tiers, waiver, Stress and feature end). `AutomationBatchTransformTest` applies a form batch built from a test
catalog entry on the host and checks the host's stat totals, the last-HP drop and the refusal of a malformed form.

### Card borrowing

Card borrowing (Copycat) is **one reusable step, not a registered handler**. The step follows the pilot pattern (a host-built result
after the run): the browser asks, the run emits a closed operation, the host builds the copy from its own data in the batch's transaction.

**`borrowCard {prompt, maxLevel, as}`** (a top-level step of an action rule; `maxLevel` 1-12; schema, both validators and the shared
conformance fixtures). It asks the `borrowCard` interaction (`BorrowRequest {prompt, maxLevel}`) before anything is paid. The answer is
`BorrowChoice {actor, from, name, level}` (the lending character's ID and name, the card and its printed level); a card above `maxLevel`,
an empty name or lender, or a missing picker fails the run (code `interaction`). It binds `{name, level, from}` to `as` (type
`{object: {name: string, level: number, from: string}}`) and emits `{type: "borrowCard", source, actor, card, level, maxLevel}`. The
source's other steps pay for the card (the cost may read `results.<as>.level`) and report it. The sheet's picker is Copycat's dialog
(`pickCopycatCard`: the host's `GET /api/copycat/<id>` list of the other active characters' catalog cards of level 1 to the step's
`maxLevel`, searchable, with each card's Hope cost and the unaffordable ones disabled).

**A card borrows because of this step, not its name.** A card whose automation has a `borrowCard` step is a *borrowing card*
(`CopycatCards.borrows`, `borrowsCards` in copycat.ts): only such a row keeps a `borrowedCard` through a save, the candidate list
requires one in the borrower's loadout, and a borrowing card is never offered or accepted as the card to borrow. Every row that
holds a `borrowedCard` contributes the borrowed card's rules. The keys of a borrowed card keep the fixed `Copycat/<card>` namespace. The
candidate list is fetched when the player presses the button, not before a roll, so no round trip precedes a visible roll.

**Host.** `AutomationBatch` checks the operation (closed shape; `level` 1 to `maxLevel`; the source is a card of the batch's
snapshot; at most one per batch; never in a claim) and returns it in `Result.borrowings`. `OnlineSessionServer.applyBorrowing` then
applies it to the acting sheet before the batch is saved, in its transaction: the source row must be the acting character's own
borrowing card (by its instance ID); the lender must be another active character who still holds the card in the loadout, and the card
must not be a borrowing card; the card's catalog level must be the operation's `level` (409 "That card's level changed" otherwise, so the
browser's cost followed from the real level); `installBorrowedCard` ends the card borrowed before, stores the copy of the catalog card on
the row as `borrowedCard` (`CopycatCards.prepare`) and raises `compendiumRevision`. The batch's own operations pay the Hope and spend the
use. As everywhere (no anti-cheat checks), the host trusts the batch's `maxLevel`, Hope spend and use like any other v2 batch: it does not
re-check that they accompany the operation or are right. The Hope is checked when the batch commits (the picker disables a card the
character cannot afford).

**Ending a borrowed card.** A borrowed card ends (`CopycatCards.clear`, `clearBorrowedCard`) on a rest, when the lender vaults the card,
or when it is replaced. Ending it removes the effects, pools and usage under its `Copycat/<card>` names, the saved state under its source
keys `<row instance ID>/borrowed` and `<row instance ID>/borrowed/spell:<spell>` (`automationState.sources`) and the effects whose
`sourceKey` is one of them, so the next card never inherits a spent counter. The Copycat's own use (`card:Copycat`, key
`<row instance ID>`) is kept.

**Namespacing an effect group.** `prepare`/`prepareBorrowedCard` rewrite an effect's `group` (an ID) to `Copycat_<card>_<group>`
(characters other than letters, digits, "_" and "-" replaced by "_", at most 128; `CopycatCards.borrowedGroup`, `borrowedGroup` in
copycat.ts) so the copied card still validates. Every `Effect.group` of the borrowed card is rewritten the same way wherever an Effect
appears (an applied effect, a `setMode` effect, a `linked` grant's effect, an effect's own nested rules), so the groups still match one
another. Other "group" fields name something local to the borrowed source and keep their text: a `setMode`/`clearMode` mode group and its
`modes` references (saved under the source's own `<row id>/borrowed` record), a resource `group` and a roll-claim `group`. Only the effect
field changes (a group is not replaced wherever the same text occurs). No maintained card uses effect groups or modes; the tests use
synthetic cards.

**Report.** The report is the cost line "spent N Hope" and "Copied <card> from <lender>; ends on any rest or when that actor vaults the
original card." under the title "Copycat".

**Tests.** `card-borrowing.test.ts` runs Copycat's cost, blocker and use limit, pins the batch it builds in `card-borrowing-batch.json`
(applied on the host by `AutomationBatchBorrowCardTest`), runs a reuse fixture with another name, prompt, maximum and cost ("Mimic":
Stress equal to the card's level) and covers the namespacing and clearing of a borrowed card. `AutomationBatchBorrowCardTest` and
`CopycatCardsTest` cover the operation and the namespacing and clearing on the host.

### Card vaulting

Card vaulting, card swaps, Sorcerer Channel Raw Power, chosen effects (Sorcerer Transcendence) and the Vitality card are expressed with
**primitives, not a registered handler**: one step, `moveCard`, plus `choose`, `branch`, `applyEffect`, `change` and `grant`.

**`moveCard {operation, prompt?, permanent?, as?}`** (a host batch operation `{type: "moveCard", source, operation, card, at, own?, permanent?,
take?, takeAt?}`; not in a passive or claim rule) moves a card of the acting character:

- `vault` without `prompt` moves the source's **own** card from the loadout to the vault: the loadout row holding the source's instance ID (a
  card source's row, or, for a borrowed source or a card's spell, the row it lives on; `own: true`). A source with no loadout row fails the run
  ("This card is no longer in your active loadout.").
- `vault` with `prompt` asks (the `choose` interaction, one option per loadout card, "<name> (level N, <domain>)") for any loadout card and moves it
  ("No cards in your active loadout." when there is none).
- `permanent` (only with `vault`) also marks the vaulted card `permanentlyVaulted`: it cannot return to the loadout. A character with a fixed
  testing loadout (`testingCharacter`) keeps the card in place, marked.
- `swap` (requires `prompt`, cannot be `permanent`) asks for a vault card that is not `permanentlyVaulted` ("No cards in the vault.") and exchanges
  it with the source's own loadout card in that card's position, without a Recall cost. A fixed testing loadout cannot swap ("The testing loadout
  cannot be changed.").
- `as` binds the card that went to the vault (for a swap, the source's own card), as `{name, level, domain}`. A step cannot read other card fields.

The browser reads the cards through `CharacterQueries.cards(source)` (`dispatch.ts`); a run without it fails with `unavailable`. The operation names
each card by position and name, and the host (`AutomationBatch.applyCardMove`) checks both against the saved loadout and vault (409 "The cards changed
while this workflow was running" or "This card is no longer in your active loadout."), that `own` names the row the source's instance ID names (400),
refuses a swap on a fixed testing loadout or with a permanently vaulted card (409), moves the card and raises `compendiumRevision`. A claim batch
cannot move cards. Nothing host-bound precedes a roll: a move commits with the run that reads the posted roll.

The report line reads "moved <card> to the vault" ("... permanently"), or "replaced <own> with <card> without Recall cost".

**Patterns.**
- A domain card's roll trigger that vaults its own card after the roll (Counterspell) ends with `moveCard {operation: "vault"}` after the trigger's
  other steps; the trigger's own gates, such as `successIfKnown`, decide whether it runs.
- A swap action of a domain card (Codex-Touched) ends with `moveCard {operation: "swap", prompt: "Choose a card from your vault."}` after the
  action's cost, uses, steps and report.
- Channel Raw Power is `moveCard {operation: "vault", prompt, as: "card"}`, a `choose` of "hope" or "damage", and a `branch`: Hope equal to the
  card's level (`change gain`, capped by the Hope track) or an effect applied with the bindings `card`, `level` and `bonus` (twice the level), whose
  text reads "<card> (level N): +B damage on one spell." and whose roll options read their value as `params.bonus`. The choices are asked one after
  the other.
- Chosen effects (Transcendence) are a `choose` of exactly `count` different options and, per option in order, a `branch` applying its effect and
  reporting "Gained <effect>: <benefit>." (`presentation.explicitReport`). An option that asks for a trait asks a nested `choose` of the six traits
  and applies one effect per trait (the trait in its modifiers' stats and appended to its name); at most one option asks.
- Vitality (`specialAction: "vitality"`): see [Special card actions and permanent effects](#special-card-actions-and-permanent-effects).

**Vitality.** Vitality marks its card `permanentlyVaulted`. The action never writes the state `vitalityBenefits`: its legacy slot mirrors the sheet
field, and `migrateVitality` (host and browser) would add a second, marked `vitality-permanent` effect to a sheet that has the benefits but no marked
effect (double thresholds, double slot removal). The effect carries no `vitality` marker, so the legacy Vitality save checks and removal markers do
not apply to it; removing it in edit mode reverses its recorded grants (`removePermanentEffect`) and, as nothing records the benefits, the card stays
vaulted and its action is available again only to a fixed testing loadout.

**Tests.** A workflow that moves a card is one `moveCard` step with the primitives around it, not a handler. Reuse fixtures in
`card-vaulting.test.ts`: "Stone Pact" (a class feature vaults a chosen card and clears Stress equal to its level), "Mirror Gate" (a card of another
domain swaps with a vault card), "Mirror Ward" (a roll trigger vaults its card for good) and "Primal Boon" (chosen effects as `choose` + `branch` +
`applyEffect`, one choice). The test pins its batches in `card-vaulting-batches.json`, which `AutomationBatchCardVaultingTest` replays on the host
(including the refusals of a changed loadout, a fixed testing loadout and a permanently vaulted card). The roll-trigger scenario applies its card move
without the posted roll the real batch names.

### Feature grants

Feature grants need **no handler and no new rule or step**: they are catalog presentation, two optional fields of
`Automation.presentation` (JSON Schema, both validators through the shared schema, conformance fixtures):

- `presentation.grantsFeatures` (1-64 distinct labels): the other features of the same source that the feature grants. A character
  that holds the feature but not the named one gets a catalog copy on load, and a held copy's text refreshes (`updateCharacterAutomation`,
  counters and usage are kept). Class, subclass and heritage features only.
- `presentation.groupGrantedFeatures: true`: nests the unambiguously matched granted features under this feature on the sheet,
  quick access, creation and the compendium. `false` reads as absent.

`feature-groups.ts` (`grantedFeatures`, `groupFeatures`) reads the `presentation` of a block with `rules`. The host never reads
either field. `feature-grants.test.ts` checks the grouping and the on-load hydration.

**Party downtime.** A feature's party downtime action is granted to the party by a host-applied `Effect.linked {to: party}`
(`LinkedGrants`, see [Linked grants and source ends](#linked-grants-and-source-ends)) whose effect carries the downtime action;
see [Party downtime](#mutagens-locked-hp-and-party-downtime). The Troubadour songs run on the host
(`OnlineServerFeatureClaimsTest.songsApplyOwnerBenefitsAndPersistOneClaimPerPlayer`,
`interruptedSongClaimRecoversTheSheetAndMarkerBeforeRetrying`: invitation, one claim per player, Virtuoso's second use, recovery of
an interrupted claim).

### Mutagens, locked HP and party downtime

Blood Hunter's Mutagens and features that share a downtime move with the party run on generic fields and steps; neither adds a handler.

**`Effect.lockedHp`** (a whole number from 1 to 1000, or an expression evaluated as the effect is applied; only with `duration: "rest"`,
code `effect`; a linked effect carries a literal, code `context`; JSON Schema, both validators, the shared conformance fixtures). The
instance stores the evaluated number (browser runtime, rest and damage resolutions; the host's batch refuses anything but a whole number
from 1 to 1000 on an effect that lasts until rest), the HP it keeps marked joins permanently marked HP as the healing floor every clear of
HP stops at (`hpHealingFloor`, `DeathMoves.hpHealingFloor`), the sheet does not let the holder dismiss the effect and the host refuses a
save that drops it before a rest, and the next rest releases it before its healing (rest hook 1: `resolveRestOnSheet` removes `lockedHp`
effects of duration `rest`). A host-applied watch rule admits a literal `lockedHp` only (`isHostWatch`).

**`restConfig.afterRefresh`** (a downtime action rule only, code `context` elsewhere): the move's steps run after the rest's own
changes (hook 5: the long-rest loss, effect expiry, resets and counter refreshes) and after the other post-rest brews, before the
`rest.ended` choices, in the order the moves were picked. A brew placed there is not expired by the rest, its costs are not refreshed by
it and its HP cost does not count as the rest's recovery (`noRecovery` reads HP and Stress as the moves left them). With `additional` the
move has a slot of its own.

**Rest questions.** A downtime action rule's top-level `choose` steps are asked by the rest dialog before the rest (`restQuestions`;
`RestPick.choices` holds the chosen option IDs by the step's `as`) and bind `results.<as>` as the runtime's `choose` does. An option is
offered while its `condition` holds, and the answer must be `min` to `max` (capped by the options offered) distinct available IDs, else the
rest fails with `<source>: <prompt>: choose <min>-<max> distinct available options` and changes nothing. While the moves are listed an
unanswered `choose` stops the check, so it never hides a move. A rest choice (a rule on a rest event) cannot ask a question. How the
questions read `optionsFrom` and earlier answers is described under [Ancestry choice](#ancestry-choice).

**Effect instances read their `params`.** The Mutagens trait effect reads `params.increase`, `params.decrease` and `params.bonus` of its
instance, which the typed held-effect params of [mitigation rows](#stored-rolls-stored-damage-and-effect-instance-bindings) make a valid source (browser
`ValidationOptions.params`, host `SourceAutomation.paramTypes`).

**Mutagens.** The Mutagens action is one downtime rule (`restConfig {additional, afterRefresh}`): `choose` the trait to raise
(`increase`) and a different trait to lower (`decrease`), `choose` the benefits (1 to the maximum the character's features allow, an
option's required feature its `hasFeature` condition), a `require` that the traits differ, a `branch` that pays the extra cost when more
than one benefit was chosen, `applyEffect` of the trait effect `Mutagens` (bindings `increase`, `decrease` and `bonus`, the base trait
bonus raised by features; its passive rule `modify`s each trait by `params`), one `branch` + `applyEffect` per benefit (stacking
`replaceKey`, so a benefit replaces its earlier instance) and, when more than one benefit was chosen, the debuff `Volatile Toxins` with
`lockedHp` of the HP cost. The previous lock is released before the healing, the brew runs after the refresh and has a slot of its own,
and a failure (a pick, or no free HP) changes nothing. The report line lists each step (`spent 1 HP, gained Mutagens, gained Ironskin,
...`); the dialog asks for the traits and benefits with nothing pre-selected; the benefits are applied in the catalog's order, not the
pick order; the lock effect names the Mutagens feature as its source.

**Party downtime.** A class or subclass feature whose downtime move every party member may take keeps no action of its own. Its rules are
two host-applied watch rules (the transition decides): `party-downtime-grant` (enter of the source, rule condition
`!hasEffect("<name> (party)")`) applies the manual grant effect `<name> (party)` whose `linked {to: "party"}` effect, named after the
source, carries the actions (their downtime rules, with their pool bindings), and `party-downtime-revoke` (exit) removes the grant
(`fromSource`). `LinkedGrants` ([linked grants](#linked-grants-and-source-ends)) gives every party sheet the linked effect, the
holder's own included, so each member (the owner too) takes the move once from the rest dialog (the [rest dialog](#rest-and-downtime-actions)
lists the downtime actions of active effects; the label is `<name>: <button>`), and drops the copies with the grant. A shared move that
falls back when a pool another source defines is missing does so with a plain `branch` that the rest dialog runs (Martial Preparation).

**Tests.** Browser: `mutagens.test.ts` and `party-downtime.test.ts` (the rest, its order, the host copy). Host:
`AutomationBatchLockedHpTest`, `OnlineServerRestAndDowntimeTest.aBrewedEffectKeepsItsLockedHpUntilEitherRest` and
`MartialPreparationGrantsTest` (grant, copies, removal).

### Linked grants and source ends

Effects that one character gives the whole party (for example Circle of Power and Moonbeam) and effects that end on the applying actor's
damage (Patron's Mantle, Blood Maledict) use **primitives, not a registered handler**: an effect field the host reconciles across the
party, and an end condition on the applying actor.

**`Effect.linked {to: "party", effect}`.** While a party sheet holds a v2 effect instance with `linked`, the host
(`LinkedGrants.synchronize`, in `normalizeDeathChanges` after the effect lifecycle, so on every saved sheet change and
every host batch) gives every party sheet one copy of `effect`: the holder's own and offline characters' included. The party
is every campaign actor that is not disabled and has a saved player sheet (the map `normalizeDeathChanges` builds). A copy
is stored as a host batch stores an effect (the definition without `duration`, plus `id` `linked-<holder>:<grant id>`, `until`,
`source` = the grant's `source`, `sourceActorId` = the holder, `sourceKey` = the grant's `sourceKey`, empty `params`) and
`linkedFrom: "<holder id>:<grant instance id>"`. The grant records its recipients in `linkedRecipients` (the host keeps the
list its stored copy recorded, so a stale saved copy cannot reissue), and a recipient that removed its copy is not given it
again; a new activation (a new grant instance, for example after `replaceKey` stacking) grants again. A copy whose grant is not
held any more is removed. The copy lasts by its own `duration` and lifecycle like any instance. Validation (TS, Java, the shared
conformance fixtures, and the batch's `validateEffect`): the linked effect is a full effect, validated in place, without
`bindings` (nothing is evaluated for a recipient) and without its own `linked` (code `context`). A disabled holder's copies are
kept by `restoreDisabledSourceEffects`. For example Circle of Power's grant gives +2 thresholds, +2 Evasion and an attack option
+2 on by default, until rest, and Moonbeam's a Spellcast option +1 on by default, until scene.

The party map of `normalizeDeathChanges` (current stored sheets, in the store transaction of the change) is what `LinkedGrants` reads.
The browser's copies of the other characters and cross-actor batch operations are described in
[Host-linked actors](#host-linked-actors); the stacking mode `replaceSourceEverywhere` and the `selectTargets` modes `all` and
`anyActor` in [Remaining host-linked workflows](#cross-character-audiences-targets-and-exclusive-effects); `Effect.requiresSourceEffect` in
[Witch and linked leftovers](#watch-conditions-cast-bound-claims-and-effect-state); grants to an item's holder and shared pools in
[Witch items and linked pools](#item-held-grants-and-bound-source-pools).

**Source ends (`ends[].actor: "source"`).** An end on the applying actor runs only on `damage.after` (validation code
`context` for another event or an `unlessOption`) and its `when` reads `event.damage.severity` only. The producer is the
host's damage notification of the applying actor (`/api/damage-taken`, which the browser sends after a hit of Severe or worse,
and the Bone/Valor damage path): `HostEffectLifecycle.afterSourceDamage` runs `EffectLifecycle.endFromSource` on every active
actor's stored sheet for the v2 effects whose `sourceActorId` is the damaged actor, the actor's own sheet included, then settles.
The holder's own `damage.after` (browser `endEffects`, host `end`) never runs a source end. An effect that ends on its applier's
Severe damage declares `{event: "damage.after", actor: "source", when: "event.damage.severity >= 3"}`. An instance always names its
applier, so the host ends it when it hears of the damage (Online Play only, after the damage report).

**Tests.** `linked-grants.test.ts` checks that a grant links its benefits to the party and that a recipient's copy gives the benefits'
totals and roll option on matching rolls only, and that the holder's own `damage.after` does not run a source end. `LinkedGrantsTest`
covers a recipient that removed its copy, copies ending with their grant, a new activation granting again, and the batch storing a
linked grant and refusing a linked effect that grants another.

### Splendor workflow

Splendor's card workflows use **primitives, not a registered handler**. Stunning Sunlight is the one that touches only the acting
character; the others are described with the primitives they use: the healing workflows (Healing Hands, Second Wind, Salvation Beam) in
[Host-linked actors](#host-linked-actors), Resurrection and Reassurance's other-player audience in
[Remaining host-linked workflows](#cross-character-audiences-targets-and-exclusive-effects), and Conjured Steeds' benefits per Hope spent in
[Witch and linked leftovers](#watch-conditions-cast-bound-claims-and-effect-state).

**Stunning Sunlight.** The rule is an after-roll rule of its card (`on: source:card:Stunning Sunlight`, `chatButton: "primary"`) whose condition
requires a known success (or an unknown outcome), the Spellcast tag and no reaction tag. Its steps: `requestAmount` of Hope (1 to the Hope
held, "Not enough Hope" otherwise, the dialog's bounds), `spend` of that Hope, the report line "That many targets make a Reaction Roll
(14).", `roll` 3d20+3 and 4d20+5 (the damage of the targets that succeed and fail the Reaction Roll), and one report line per result with
the faces and total. The report reads "spent N Hope" and the Reaction Roll line, and the dice are rolled by the sheet, like every v2 roll,
not by the host. A Copycat-borrowed Stunning Sunlight (roll tag `card:Copycat/Stunning Sunlight`) offers and runs the rule too.

**Tests.** `stunning-sunlight.test.ts` covers availability on the Spellcast roll of its own card, the amount bounds (an amount outside
1..Hope is refused without paying anything), the borrowed card, and pins the batches in `stunning-sunlight-batches.json`, which
`AutomationBatchSplendorSunlightTest` replays on the host (and refuses a spend of more Hope than the character holds).

### Help an Ally

Help an Ally uses **primitives, not a registered handler**: Help an Ally stays a core move with its core dialog and host announcement, and
JSON defines the ways to help, the dice, the costs, the helper's extras and the consumption.

**Steps.**
- `helpAlly {die, spellcastOnly?}` (`die` one of 4, 6, 8, 10, 12, 20, 100): the rule is a way to Help an Ally. Directly in an action
  rule, at most once (code `context`, TS and Java validators and the shared conformance fixtures). Its run emits `{type: "helpAlly",
  source, die, spellcastOnly?}`. The sheet runs such a rule only from the core Help an Ally dialog (its button opens the dialog with the
  rule selected, `AutomationSheetOptions.helpAlly`; `runSourceAction` refuses it): the dialog lists the active sources' help rules beside
  the standard help (`helpChoices`, with their cost and blocker) and commits the chosen rule (`runHelpAlly`) with the ally's Online Play
  ID added to the operation (`ally`) and no report (`reports: []`).
- `helpDie {die}`: a passive declaration; while its rule applies (its condition holds, its source is active), help this character
  gives uses at least that die. The dialog (`largestHelpDie`) and the host (`PassiveStatFold.activePassiveOperations`) read it.
- `helpExperiences` and `helpEvasion {amount, counter}`: host-read markers, directly in an unconditional passive rule (code `context`).
  `helpExperiences` offers the ally the helper's Experiences. `helpEvasion` names a counter of its source with a literal maximum (codes
  `reference`, `value`): the first help with a Hope cost while the counter has a use left spends that use (in the source's saved state)
  and gives both characters `amount` Evasion until the end of the scene (the Helper effects).
- `dualityDice {operation: "helperDie", size}` (before a roll, an advantage die size): a helper's advantage die. It votes for advantage
  (`RollVotes.helpers` counts it apart from the roller's own) and folds into `BeforeRollFold.helperDice`.

**Host.** `AutomationBatch` accepts one `helpAlly` operation per batch from its run's source: the run's rule must be an action
rule with a `helpAlly` step of the same die and restriction (403), the ally another active character with a saved sheet (loaded
into the batch). `OnlineSessionServer.giveHelp`, shared with the standard help request (`resolveHelpAlly`), raises the die by the
helper's declarations, adds the helper's Experiences, gives the helper armor's Evasion (the `helpEvasion` counter) and posts the
`helpAlly` announcement in the batch's transaction.

**The ally's roll (no host round trip before it).** The roll is sent through the ordinary roll path: the roll dialog adds each
selected helper die as its own contribution (labelled with its help effect's name, rolled only when the roll has advantage, beside the
roller's own advantage die when the roller ticks "Also roll your own advantage die"; otherwise listed as consumed with expression `0`)
and names them in the request's `advantagePool {labels, sourceKeys}` (`addHelperDice`). The host (`HelpAllyRules.pool`, a Duality
action roll only, every label a contribution of the roll) records `helpAlly {highest, helpers, sourceKeys, labels}` on the roll and
keeps only the highest of the roll's single advantage dice (`refreshPool`, which also runs after a later dice edit). The help effect's
removal (and the Experience's Hope) commit with the roll's other options after the send.

The helper's Experiences are an inline choice on the help option's row, and the chosen Experience's contribution is labelled like the
help option. The roll is rolled first and the host does not re-check the roll's help (no anti-cheat checks). The help effect is not
protected against sheet edits.

**Wire and compatibility.** Additive: `helpAlly` is a batch operation and `advantagePool` an optional roll field; a v2 help effect
exists only on a host that builds them, which also pools the roll, so no capability flag is needed. `OnlineProtocol.VERSION` and
`RemoteCompatibility.VERSION` are unchanged.

### Tag Team

A Tag Team Roll is a core move (each player may initiate one per session for 3 Hope, with one other player character); the host
runs it (`TagTeamService`), and JSON only adds markers the host reads from the active sources.

**Steps.** Both are host-read markers, directly in an unconditional passive rule (code `context`, TS and Java validators and the
shared conformance fixtures); the browser runtime emits them unchanged (`copied`) and the host reads them with
`PassiveStatFold.activePassiveOperations`.
- `tagTeamBonus {extraUses?: 1..10, partnerHope?: 0..10}` (at least one field): `extraUses` more Tag Team Rolls the character may
  initiate per session (Camaraderie); `partnerHope` is the Hope an ally pays to initiate a standard Tag Team Roll with this character
  (the smallest of the partner's markers counts).
- `tagTeamWay {hope: 0..10, partners: 1..2, counter, sessionLimit?, pair?}`: another way to initiate a Tag Team Roll, offered beside the
  standard one: it costs `hope` Hope, takes `partners` partners, spends a use of the source's counter `counter` (a counter of the source
  with a literal maximum, codes `reference` and `value` as for `helpEvasion`) and counts against the session limit unless `sessionLimit`
  is `false`. With `pair`, every partner must hold an active `tagTeamWay` with the same `pair` (Rings of Alliance).

**Options (`GET /api/tag-team/options?actorId=`).** `{used, max, hope, ways, partners}`: `used` is the sheet's `usage.tagTeam.used`,
`max` 1 plus the active `extraUses`, `hope` the current Hope. `ways` starts with `{id: "standard", hope: 3, partners: 1, sessionLimit:
true}`, then one way per active `tagTeamWay` (`id` `<source instance key>:<step path>`, `name` the source's name, `usesLeft` its
counter's uses left). `partners` lists every other enabled character with an owner and a saved sheet: `partnerHope` (its smallest
active `partnerHope`), `pairs` (the `pair` of its active ways) and `busy` (already in a Tag Team Roll). Other characters' tracks are
not sent.

**Actions (`POST /api/tag-team`, `{actorId, action, teamId?, way?, partners?, pick?, damageType?}`).** The caller owns `actorId`; every
action but `start` needs a participant. `start` checks the blockers (session limit, uses left, pair, busy characters, Hope, partner
count), spends the Hope (a standard way with one partner costs that partner's `partnerHope`, else 3; another way its `hope`), the
session use (`usage.tagTeam`, per session) and the way's counter, and gives every participant a Tag Team Roll effect. `cancel` refunds
all of it while no roll is linked. `pick` chooses the roll that applies to everyone; with Fear the GM gains 1 Fear per participant (up
to the Fear maximum). `hope` claims a participant's Hope (and on a critical clears 1 Stress). `damageType` sets the type of the summed
damage. `skipDamage` lets a damaging participant of a picked Tag Team Roll go without a damage roll. `finish` (after the damage, when
the picked roll needs it) grants every unclaimed Hope and removes the leftover effects; `end` closes the Tag Team Roll after a roll
without a refund.

**The participants' rolls (no host round trip before them).** The Tag Team Roll effect (`TagTeamRules.effect`, until the end of the
scene) has one optional before-roll option `tag-team` on the next action roll (never a reaction or damage roll), on by default, that
removes the effect. The effect carries the tag `tag-team`, which Tactician's d20 Hope Die option requires (`hasEffectTag("tag-team")`).
A roll carrying the option's tag `option:effect:tagteam-<team>-<index>:tag-team` is that participant's Tag Team roll: after posting it
the host fills the participant's roll slot (its dice, total, outcome, success against the difficulty and `damaging`), refreshing it on a
roll update until a roll is picked. A roll is `damaging` when it is tagged `attack`, or when it names a source of the roller (its
`feat:`, `card:`, `item:`, `weapon:` or `armor:` tags, the key of a `featureAction:` tag, or its roll source's name) whose automation,
or a spell of that card, has an after-roll rule for the roller's own roll that reacts to the roll (`on`) with a `requestDamage` step
anywhere in its steps. After the pick, unless the picked roll failed, every damaging participant rolls damage or skips it: their next
damage roll (tagged `damage`; magic when tagged `magicdamage`, as a spell's `requestDamage` roll is) fills their damage. Damage rolls
before the pick are not linked. `/api/roll-reward` refuses a Tag Team roll; its Hope is claimed on the Tag Team Roll.

**Chat.** The host posts and saves one chat message per event, from the acting character's owner with `actorId` the acting character,
a plain text (`tagTeam.event.<kind>`) and `tagTeamEvent: {kind, team, hopeSpent?, fearAdded?, hopeGained?, damageTotal?, damageType?}`
(`team` as it is at that moment): `start` (with the Hope spent), `cancel` (with the Hope refunded), `pick` (saved in the same store
transaction as the Fear it adds, with `fearAdded`) and `damage` (on a finish with linked damage: the total, the type and the participants
whose Hope the finish granted). A finish without linked damage and `end` post nothing.

**State.** The Tag Team Rolls are campaign state (`Campaign.tagTeams`), saved with the sheet changes and chat messages of an action in
one store transaction (`CampaignStore.saveSheetsAndTagTeams`, the `$tagTeams` journal entry), published as the map state key
`tagTeams` and shown read-only to the DM below the countdowns at the top right of the map (`Host.tagTeamsChanged`, `dmmt.ui.TagTeamOverlay`). A new
session and the end of a scene clear them (no refund; the effects last until the end of the scene).

### Group Action Rolls

A Group Action Roll is a core move the DM starts (`/group`, [DM chat](DM_CHAT.md)); the host runs it (`GroupActionService`,
`GroupActionRules`). No JSON markers take part.

**State.** At most one open group action: `{id, createdTs, trait, judged, difficulty?, leader?: {actorId, name}, supporters: [{actorId,
name, roll, success?, marked?}]}`. `trait` is the trait the DM requested for every roll. `difficulty` is the DM's hidden Difficulty. It is campaign state (`Campaign.groupActions`), saved with an action's chat
message in one store transaction (`CampaignStore.saveGroupActions`, the `$groupActions` journal entry), and reported in full to the DM's window
(`Host.groupActionsChanged`, `dmmt.ui.GroupActionOverlay`). It is published without `difficulty` as the map state key `groupActions`.
`judged` says whether a Difficulty was set. A new session and the end of a scene clear the group actions.

**Prompt.** `start` posts and saves a DM chat message with `groupActionPrompt: {id, trait}` (text `chat.groupActionPrompt`).

**Support rolls (no host round trip before them).** A reaction Duality roll tagged `groupSupport:<id>` from a character that neither
supports nor leads yet joins the group action as a supporter. Its slot is `roll {id, ts, label, total, crit}` and `success` is
`crit || total >= difficulty`. Without a Difficulty `success` stays open until the DM sets it (`marked`). A roll update refreshes the slot
and the judgement.

**The leader.** `POST /api/group-action {actorId, groupId, action: lead | stepDown}`. The caller owns `actorId`. `lead` needs a free
lead and a character that did not support; `stepDown` frees the lead again before the lead roll.

**The lead roll (no host round trip before it).** The leader's Roll lead button opens an action roll of the requested trait, tagged
`trait:<trait>` and `groupLead:<id>` (`SheetBus.actionRoll`). The roll dialog adds one fixed breakdown entry per judged supporter
(`groupAction.lead.contribution`, `1` or `-1`, from the live group action when the dialog opens; `RollDialogOptions.fixedContributions`)
and cannot be switched to a reaction roll. The leader's action Duality roll tagged `groupLead:<id>` ends the group action. The host
does not check the trait or the entries.

**DM.** `OnlineSessionServer.dmGroupActionStart(trait, difficulty)`, `dmGroupActionMark(id, actorId, success)` (null: back to the
Difficulty) and `dmGroupActionEnd(id)`.

### Reaction Rolls

A Reaction Roll the DM asks for (`/reaction`, [DM chat](DM_CHAT.md), or `OnlineSessionServer.dmReactionPrompt` from an adversary's
reaction feature) is run by the host (`ReactionRollService`). No JSON markers take part.

**State.** At most one open reaction roll: `{id, createdTs, trait, judged, difficulty?, rolls: [{actorId, name, roll, success?, marked?}]}`.
A new prompt replaces it. It is campaign state (`Campaign.reactionRolls`), saved with its prompt in one store transaction
(`CampaignStore.saveReactionRolls`, the `$reactionRolls` journal entry), reported in full to the DM's window (`Host.reactionRollsChanged`,
`dmmt.ui.ReactionRollOverlay`) and published without `difficulty` as the map state key `reactionRolls`. A new session and the end of a
scene clear it.

**Prompt.** The DM chat message carries `reactionPrompt: {id, trait}` (text `chat.reactionPrompt`); older prompts have no `id`.

**Rolls (no host round trip before them).** While the prompt's reaction roll is open, its buttons (chat card and map panel) open a
reaction roll tagged `reactionPrompt:<id>`. The first such reaction Duality roll of a character is recorded as `roll {id, ts, label,
total, crit}`, judged like a group action's support roll (`crit || total >= difficulty`; without a Difficulty `success` stays open until
the DM sets it, `marked`). A roll update refreshes the slot and the judgement. Without an open reaction roll the buttons open an
untagged reaction roll.

**DM.** `OnlineSessionServer.dmReactionStart(trait, difficulty)`, `dmReactionMark(id, actorId, success)` (null: back to the Difficulty)
and `dmReactionEnd(id)`.

### Host-linked actors

The browser holds a current copy of every party member (the host-linked actor data, read alongside the host's party map described in
[Linked grants and source ends](#linked-grants-and-source-ends)), so workflows that target or change another character (target
actions, Hope transfer and distribution, the Splendor healing workflows) use **primitives, not a registered handler**.

**Data (`linkedActors`).** The host sends every client a copy of each active campaign actor with a saved player sheet (`LinkedActors.snapshot`):
`{id, name, level, hp, stress, hope, armorTrack ({on, slots} each), permanentHp, lockedHp, effects: [{id, key, source?, sourceActorId?, group?,
protected?}]}` (an effect's `key`, else a legacy effect's name; `source` its `sourceKey`; `protected` a permanent effect; `lockedHp` the sum of its
effects' locked HP). A DM-managed effect is never listed (a secret curse's name stays private; no automation reads another character's DM
effects), though its locked HP counts. The message `{type: "linkedActors", full: true, actors, removed: []}` always carries the whole set: on
joining (after `hello`) and after every change of a sheet (`sheetChanged`, so every save path and batch). The host keeps the copies in memory while
clients are connected (built from the store when the first client joins, then updated from each saved sheet, the batch's or feature action's own
sheet where the caller has it), builds and enqueues every set under the server lock (so a joining client's set and a later change's set stay in
order), and queues it under one outbox key (`sendLatest`), so a newer set replaces one still queued and a burst of saves queues one message per
connection. No host request precedes an action or a roll. The sheet keeps the copies (`online-sheet-options.ts` `applyLinkedActors`) and turns the
party members' copies into actor snapshots (`linkedActorSnapshot` in dispatch.ts; derived stats and traits read 0, as a claim's inviting character)
that every run of the sheet's context holds in `state.actors` (`AutomationSheetOptions.actors`, `SheetViewOptions.partyActors`), each with its
member's `connected`. Additive: an older client ignores the message; `OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION` are unchanged.

**Expressions.** The actor shape has `effectKeys` (`array<string>`, at most 1000): the keys of the effects the actor holds, as the snapshot lists
them (TS and Java validators, `actorRecord`, `HostActor`, the shared validation and evaluation conformance fixtures). A rule reads another
character's effects through it (`contains(locals.target.effectKeys, "...")`).

**Batch.** A `change` of another actor's core track and an `applyEffect`/`removeEffect` held by another actor load that actor's stored sheet into
the batch (`automationBatchTargetIds`, an active actor with a saved sheet, else 403) and apply to it in the batch's transaction; the staged `before`
must equal the live sheet and `after` follow from it, so a change staged from a stale copy is refused (409, "The resource changed while this
workflow was running") and the sheet refreshes from the next copy. An effect the batch applies to another character names the acting character as
`sourceActorId`. Every changed sheet is saved, normalized and sent (`sendFeatureState`, which also sends the new copy). For example a Hope transfer
(Close-Knit) is `selectTargets {from: "connectedParty", includeSelf: false, min: 1, max: 1}`, a `forEach` over the target with a `require` that the
target has Hope room, `requestAmount` (1 to the smaller of the actor's Hope and the target's Hope room), `spend` of that Hope and `change gain` of
the target's Hope.

The target is chosen in the run after the costs (a cancelled choice pays nothing); Close-Knit asks for the target before the amount. Report lines
follow the v2 runtime ("Ally: cleared 1 HP", "spent 2 Hope"); Salvation Beam reports a Stress line per ally. A Salvation Beam amount above an ally's
recoverable HP (locked HP, which expressions do not read) heals what it can and charges only the HP cleared. The Healing Hands lock is an ordinary
v2 effect: it is not restored by `SplendorActions.preserveSave` against a sheet edit (no anti-cheat checks). A refusal of a stale copy answers 409.

**Spent uses of other characters (Invigoration).** The host listing `/api/splendor/<id>` lists each saved v2 counter with a use spent and a rest,
scene or session reset, keyed `v2:<source key>/<counter>` (`SplendorActions.v2CounterKeys`, `v2LimitedFeature`: the source's saved name, its row's
text and the counter's literal maximum), and the restore lowers that counter's `used` by one.

**Tests.** `host-linked-actors.test.ts` runs test catalog entries showing each mechanism on a v2 sheet with linked party members (snapshots, target
actions, Hope transfer and distribution, the healing workflows, shared uses and configured report texts), and pins the batches in
`host-linked-actor-batches.json`; `AutomationBatchLinkedActorsTest` applies batches of the same shapes, built from test catalog entries and fictional
sources, on the host (every character's tracks, effects and the summoning circles' pools), refuses a stale copy (409) and a target missing from
the batch (403), checks `LinkedActors.snapshot`, and spends a shared use once and refuses a second
(`aSharedUseIsSpentOnceAndASecondUseIsRefused`).

### Cross-character audiences, targets and exclusive effects

Rules that read another player's roll, reach every character or any actor, or keep one caster's effect on a single character are expressed
with **primitives, not a registered handler**: the roll audience `otherPlayer`, `selectTargets {all: true}`, `selectTargets from: "anyActor"`, the
effect stacking `replaceSourceEverywhere` and the Splendor kind `resurrection`. For example Halfling (Luckbringer), Skykin (Eye of the Storm), the
`bard` class entry (Rally), Reassurance, Resurrection, Book of Ava (Tava's Armor), Book of Sitil (Parallela) and Wall Walk use them.

**Primitives** (each in `schema.ts`, the JSON Schema, both validators where a constraint applies, and the shared conformance fixtures):
- *Roll audience `otherPlayer`* (replaces the retired v1 `otherPlayerOnly`): an after-roll rule for a roll that another player posted. The sheet
  decides it from the message's `fromId` and the viewing player (`RollMeta.otherPlayer`, set by `postedRoll` for another character's roll;
  `rollbuttons.ts` passes its player to `rollActions`); the host from the roll's `fromId` and the acting character's owner
  (`AutomationBatch.PostedRoll.otherPlayer`, 403 "This feature only applies to another player's roll.").
- *`selectTargets {all: true}`*: every candidate without a prompt (`party`: every character of a connected player; `allActors`: every character
  with a saved sheet; both include the acting character). Fewer than `min` fail as for a prompt; more than `max` fail the run (`choice`). A
  `party` target is a connected character with a host-linked copy. Report lines of party and allActors actions are the runtime's own ("Ally: Gained
  1 hope.", "Gained no hope (already at maximum).").
- *`selectTargets from: "anyActor"`*: every active actor, NPC tokens and characters without a saved sheet included. The Online Play sheet adds
  every other active actor of the campaign without a host-linked copy as an identity-only snapshot (`sheetless`, `sheetlessActor` in
  evaluate.ts), offered by `anyActor` alone (no new data crosses the wire). Reading its level, stats or tracks, or changing a track, fails
  (`reference`, "<name> has no character sheet"). The host accepts a batch whose operations name such an actor only to apply or remove its
  effects, and starts its sheet empty; anything else refuses (403). Such a sheet holds no character data (`LinkedActors.hasCharacter`: no HP
  track), so the host sends no copy of it: a player's character that received an effect this way stays identity-only, offered to `anyActor`
  alone, never as a party, allActors or Salvation candidate.
- *Effect stacking `replaceSourceEverywhere`*: the same caster's effect of that key and source is removed from every character before it is
  applied, so one character holds it at a time. Only on an `applyEffect` step of an action, roll or claim rule (code `context`, TS and Java).
  The run replaces it on the holder as `replaceSource`; the host loads every other active character's saved sheet that holds one and the batch
  removes it there (`AutomationBatch.removeCasterEffects`: same key, `sourceKey` and `sourceActorId`; DM-managed and permanent effects stay).
  The sweep removes only effects held before the batch (the run, only those held before the run), so one batch can give the caster's effect to
  several characters. The sweep covers only the same key and keeps DM-managed and permanent effects. The sheet does not show the sweep on other
  characters before the host's next copy arrives.
  A unique exclusive effect (Tava's Armor, Parallela) also removes any caster's effect of that name from the target first (a `removeEffect`
  step); the host accepts removing another caster's effect from another character when a later operation of the same batch applies an effect
  of the same key to that character, and refuses it otherwise (403).
- *Splendor kind `resurrection`*: Resurrection's d6 is rolled by the sheet, and the move's report line is "moved Resurrection to the vault
  permanently".

**Tests.** `host-linked-workflows.test.ts` runs test catalog entries showing each mechanism on a v2 sheet with host-linked party copies and
NPC tokens, and pins the batches in `host-linked-workflow-batches.json`; `AutomationBatchPartyTargetsTest` applies batches of the same shapes, built
from test catalog entries, on the host, and checks the sweep of the caster's earlier effects, the stale-save guard of a permanently vaulted card
and the replaced-removal rule. No wire shape is involved (`OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION` are unaffected).

### Watch conditions, cast-bound claims and effect state

Armor that reacts to a Hope or Armor change while it stays equipped, claimed effects that last only as long as one cast, claim limits that
depend on an amount, and actions that read another effect's state are expressed with **primitives, not a registered handler**: the watch
trigger's `given`, host-applied literal track changes, `Effect.requiresSourceEffect`, an expression-valued `invite.maxClaims` and the
`effectState` expression. For example Candescent Robes (Last Light Engine), Vital Ward, Conjured Steeds and the Witch: Moon mastery (Lunar
Phases, a `roll` with a `branch` per face that applies the phase effect and reads `effectState("Lunar Phases", "counter")` to advance it) use
them.

**Primitives** (each in `schema.ts`, the JSON Schema, both validators where a constraint applies, and the shared conformance
fixtures):
- *Watch trigger `given`* (an expression): the edge counts only when `given` also holds on both sheet states, before and after the
  change (a source absent from a state fails it), so the rule reacts to `condition` alone while `given` stays true (for example the
  same armor stays equipped). Browser `watchRuns` and host `EffectLifecycle.watch` (`PassiveStatFold.watchGiven`) read it alike.
- *Literal track changes in host-applied watch rules* (`isLiteralTrackChange` in lifecycle.ts,
  `SourceAutomation.isLiteralTrackChange`): a `change` of the holder's `hp`, `stress` or `armor` marks (`mark`, `clear`, `set`) or
  Hope (`gain`, `clear`, `set`) by a literal whole amount, without `target` or `as`, keeps a watch rule host-applied;
  `EffectLifecycle.watch` applies it as an expiry consequence is applied (capped by the slots, never below 0). So a reaction to a
  state the host changes too (Hope spent in a batch or a host action) is never missed, and the browser runs none of it.
- *`Effect.requiresSourceEffect`* (a key; replaces the retired v1 `requiresSourceEffect` + `activationId`): the effect lasts while the
  character that applied it holds the effect instance it was offered with. When the host attaches an invitation it records the inviting
  character's current (last) instance of each key the offered claim rules' effects require on the report
  (`actionBenefits.sourceEffects {<key>: <instance id>}`, `LinkedGrants.recordSourceEffects`); without one the batch is refused,
  409 "The source effect is no longer active.". A claim batch's new effect that requires one is stamped with the recorded
  instance (`sourceEffectId`, `LinkedGrants.claimSourceEffects`), or refused, 409 "That circle has ended. Use the invitation from
  the current cast." when the inviting character no longer holds it. `LinkedGrants.reconcileSourceEffects` (in
  `normalizeDeathChanges`, after the linked grants, so on every saved change and batch) removes every v2 effect whose applier no
  longer holds that instance (an effect without a recorded instance: any effect of the key); an effect of a disabled applier is
  kept and an applier without a party sheet holds nothing. So a claimed effect ends with its cast on the host's next save of any
  party sheet. The browser does not settle it (it holds no live copy of the applier) and shows the effect until the host's copy
  arrives. The batch accepts the field on an effect (`validateEffect`).
- *Expression-valued `invite.maxClaims`*: evaluated in the inviting run's scope when the run completes
  (`RuntimeResult.inviteMaxClaims`, a whole number from 0 to 100; 0 offers no claim).
- *Expression `effectState(key, state)`*: the number state `state` of the first effect of `key` the actor holds (its saved value,
  else the literal `initial` of the effect's own passive `state` declaration; an effect without automation is matched by name and
  answers its `counter` value for `counter`), absent otherwise. The state ID is a literal. Browser `effectStateOf` (dispatch.ts) and
  the runtime (which also reads an effect applied earlier in the same run); host `SheetQueries.effectStateOf`, `HostEvaluator`,
  `HostSubset`. A die such as the lunar phase die is rolled by the sheet.

**Tests.** `witch-linked-sources.test.ts` checks a host-applied watch rule with `given`, `requiresSourceEffect` with an amount-dependent
claim limit, and the phase die through `effectState` (advancing the held phase, reading a held phase's saved or initial counter, reading
an effect applied earlier in the same run, refusing the advance without a held phase). The wire additions are `actionBenefits.sourceEffects`
and the report's `invite.maxClaims`; `OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION` are unaffected.

### Item-held grants and bound source pools

An effect that follows a transferable item, and a recipient that spends the applying character's pool, are expressed with **primitives,
not a registered handler**: the item-held linked grant and the pool binding `bindPool {actor: "source"}`. For example the Witch: Hedge
foundation (Enchanted Talisman), Lifeblood Talisman, Rune Ward, Forest Sprites and Invisibility use them.

**Primitives** (each in `schema.ts`, the JSON Schema, both validators where a constraint applies, and the shared conformance
fixtures):
- *Item-held linked grant* `Effect.linked {to: "itemHolder", item: {name, note?, image?}, effect}` (an `item` only with
  `itemHolder`, code `context`): the host (`LinkedGrants.synchronize`) creates the item, a gear row of quantity 1 marked
  `linkedItem {sourceActorId, grantId}`, once per grant on the grant's holder (`linkedItemCreated` on the stored grant, so a stale
  save cannot create a second one); whoever holds the row has the copy of `effect` (stored as the copies of
  [linked grants](#linked-grants-and-source-ends), `linkedFrom`, reissued while it holds the item); the row is removed when the
  grant is no longer held, when its quantity is not 1 and when a second row of the same grant appears. It moves only by an inventory
  transfer: a sheet save that adds, removes or changes such a row's marker, name or quantity is refused (`LinkedGrants.validateSave`;
  fields the browser's normalizer adds on load are no change), a transfer to a disabled or non-player character is refused (the host
  reconciles the party only; a holder disabled later keeps the row until re-enabled), and the host's catalog hydration never takes it
  for a catalog item of its name. A disabled caster's row stays where it is. The batch accepts an `applyEffect` of an itemHolder grant
  only from an action rule of the run's own source that applies such a grant of that key (403 otherwise). The copy's text does not name
  the creator's actor ID.
- *Binding of the applying character's pool* `bindPool {actor: "source", label?}`: in a held effect instance that names its
  applier (`sourceActorId`), the binding reaches that character's pool through the holder's host-kept mirror under the resources
  key `source:<applier>:<pool>` (`sourcePoolKey`; without an applier it binds the holder's own pool). Reads see the mirror
  (absent: 0); a change can only lower it (its capacity is its value). The holder's effect declares no token count of its own; the
  damage dialog and roll options name and check the mirrored tokens. The host writes the mirror on every saved change and batch
  of the party (`LinkedGrants.mirrorSourcePools`, before the effect lifecycle and again after the linked grants): the applier's
  pool under the key its applying source keeps it at (`PassiveStatFold.sourcePool`, so a Copycat namespace applies; nothing stored
  reads the pool's declared initial value) while the applier still holds that source, a vaulted card included (a vaulted
  Invisibility still ends, because its resource declares `emptiesOffLoadout` and `OffLoadoutPools` empties that pool), else 0; a
  mirror no effect binds is removed, a disabled applier's mirror kept. Every drop of a mirror since the stored sheet is a spend the
  host applies to the applier's pool first (`settleSourcePools`; a rise is no spend and is written back instead of refusing the save;
  a spend the pool no longer holds is refused), whatever path saved it: a roll option's batch (whose `before` must equal the stored
  mirror: 409 when stale) or a sheet save after the damage dialog applied an option's cost. The batch accepts the key
  (`AutomationBatch.POOL_KEY`) when the run's source binds it with write access (`PassiveStatFold.poolWrite`). `label` names the pool
  in cost lines and blockers (`sourcePoolLabel`). A recipient's roll option that spends the pool (Invisibility's token) is spent by
  the batch the recipient's roll commits after it is posted, with no host round trip before the roll. A self-cast Invisibility in
  Online Play reads the caster's own mirror like any recipient.

A DM testing character that holds every class and domain card stays within the host's sheet size limit (`SheetStore.MAX_SHEET_BYTES`,
`testing.test.ts`).

**Tests.** `witch-items-and-linked-pools.test.ts` runs the talisman action (amounts, pool, grant, report), the Lifeblood cast, the
holder's mitigations through the mirror, the linked item on load, the sprites' attack option and the Invisibility cast and token spend,
and pins the batches in `witch-linked-items.json`. `WitchItemsAndLinkedPoolsTest` and `OffLoadoutPoolsTest` apply batches of the same
mechanisms, built from test catalog entries, on the host with `normalizeDeathChanges`' passes: the item the grant declares, its
transfer, spends, a refused stale or overspent mirror, the grant's end with the last token or HP, and the save check. The wire additions
are the mirror pool key and the item marker; `OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION` are unaffected.

## Rest, downtime and character lifecycle

### Rest and downtime actions

Rest choices and downtime actions run in the rest dialog. The rest resolution is code-owned (`daggerheart/rest.ts`): it reads each
rule's `restConfig` as a declaration and runs the rule's other steps on the rest's copy of the sheet (`daggerheart/rest-rules.ts`) at
the point of the rest that its event or downtime timing names. The rest is then saved (a sheet save, or the host's rest request when the
host has a part in it), so no host round trip comes before the rest's dice. No handler and no feature name is involved.

**Rest hooks, in order.** These are the points of `resolveRestOnSheet`; [rest gating and targets](#rest-gating-and-targets),
[resets and rest-coupled state](#resets-and-rest-coupled-state), [death moves](#death-moves),
[creation, burden and import](#creation-burden-and-import), [post-rest brews and party downtime](#mutagens-locked-hp-and-party-downtime) and
[feature grants](#feature-grants) build on them:

1. Core: the previous rest's `lockedHp` effects of duration `rest` are released (brew locks), the companion returns (long rest), and
   `event.rest.start` is read: the marked HP, Stress and Armor Slots and the Hope as the rest starts.
2. `rest.started` rules: choices that add moves (`restConfig.extraMoves`) or reroll the rest's dice.
3. The moves, one per slot: the core moves, then the downtime actions, each followed by the move benefits and then the `rest.move`
   rules whose `restConfig.move` names that move (without one, after every move), with `event.rest.move` and `event.rest.ally`.
4. `rest.completed` rules: the other choices, after the moves and before the rest's own changes.
5. Core: the long-rest `loss`, Wild Surge, effect expiry (`effect.expired` consequences), resource `reset`s and counter refreshes
   ("Period resets" under [Persisted automation state](#persisted-automation-state)); the effects the rest created stay until the next
   rest.
6. `rest.ended` rules: their conditions are read here, after the resets; their steps run after the post-rest brews.

A downtime action's `restConfig.additional` gives it a slot of its own that uses neither of the two moves, offered only that action;
`afterRefresh` runs its steps after the rest's own changes. A party grant of a feature needs no hook of its own: the rest dialog lists
the downtime actions and rest choices of every active v2 source, effects included, so an `Effect.linked {to: party}` effect that
carries the action offers it to each member. A post-rest brew is a downtime action with `additional` and `afterRefresh`: it takes its
own slot and runs after step 5 (the rest's loss, expiry and resets), so its effects and costs are not refreshed and its HP cost is no
recovery change (see [post-rest brews and party downtime](#mutagens-locked-hp-and-party-downtime)).

**Rest choices.** A rule on a rest event with `activation: "optional"` is a switch of the rest dialog, on by `defaultOn`; an `automatic`
one always applies and is not offered; `required` is rejected (code `trigger`). The dialog offers a choice whose `restConfig.rest` (if
any) is the rest's kind and whose requirements, costs and uses can be met (a blocked choice is hidden); its `condition` is read only as
its event fires, and a false condition skips it silently. A choice's `restConfig` may declare `rest`; on `rest.started` also
`extraMoves` (a slot per move while it is on) and `reroll` (every rest die rolled twice, the higher kept), which the rest reads before
the moves; on `rest.move` also `move` and `bonus` (the named move recovers that much more, named in its line). `longMovesInShort`
belongs to a passive rule only. A passive rule's `restConfig` (`extraMoves`, `longMovesInShort`) holds for every rest.

**Downtime actions.** An action rule with `timing: "downtime"` is a move of the rest dialog (the sheet hides it; `timing: "rest"` is
listed nowhere). It is offered while its condition holds and its requirements, costs and uses can be met, as `<source>: <texts.button
or label>`. Its `restConfig` may declare `rest`, `additional` and one of `table` (rolled after the steps: `repeat` once for the number
of results, then `dice` per result, reading `outcomes[total - 1]` clamped to the list; an outcome is a text or `{"item": "<name>"}`, a
compendium weapon, armor, item or consumable whose name the report line shows as an [item link](ONLINE_PLAY.md#item-links)), `craft` (a consumable catalog ID the host adds to
the inventory, `RestService.craftRecipeConsumables`, within the carry cap), `forage` (the host rolls the foraged consumable) and
`brew` (`{ingredients: {heal, soothe, empower, enhance, bolster, invert}}`, each the name of an inventory item: a long rest move
that brews a named potion from them, refused with any other `rest`; see [Brewing potions](ONLINE_PLAY.md#brewing-potions)). The
host reads `craft`, `forage` and `brew` from the rule's top-level `restConfig` (`hostDowntimeMoves`), keyed by the move ID the dialog sends,
`act:<legacy key>|<rule ID>` (an invalid v2 source refuses the rest). The host's rest check reads a passive `restConfig.longMovesInShort`
(`BoneValorRules.longMovesInShort`).

**What the rest runs.** A rest rule's steps run on the rest's copy of the sheet: `require`, `spend`, `use`, `change` of a core track
(gain Hope; clear or mark HP, Stress or Armor, with the healing floor and Overflowing), `change` of a character pool or local resource
(clamped to its capacity), `applyEffect`/`removeEffect` of the resting character, `consumeItem`, `roll`, `table`, `report`, `branch` and
`let`. Rolls go through the rest's roller, so the rest's dice record and reroll apply. Any other step fails the rest with its name. The
report line is `<source>: <label>: <what it did>` (`spent ...`, `gained N Hope`, `cleared N Stress`, `gained <effect>`,
`ended <effect>`, report texts; `used` when nothing happened), and `texts.report` rewrites it. A table's repeat line shows the evaluated
dice (`1d4+2`), not the expression as written. An effect a rest rule applies names its source, as every v2 run does.

**Validation** (TypeScript and Java, the shared conformance fixtures): `restConfig` directly in a passive rule, a rule on a rest event
or a downtime (or rest) action rule, at most one in a non-passive rule, with only the fields its rule kind reads (code `context`);
`bonus` requires `move`, and a downtime move has at most one of `table`, `craft` and `forage` (code `value`).

**Effects a rest creates** (an applied effect of a rest move or choice) last until the next rest: this rest neither ends them nor runs
their `effect.expired` consequences (`applyRest`'s `keep`).

**Tests.** Browser: `downtime-actions.test.ts` (each catalog entry and the rest order, the party grant's effect hook). Host:
`OnlineServerRestAndDowntimeTest` (recipe downtime moves craft their catalog consumable within the carry cap, foraging) and
`BoneValorRulesTest` (`longMovesInShort` allows one long-rest move).

### Rest gating and targets

Rest choice gates, item consumption, minimum Hope and move modifiers on the events of
[rest and downtime actions](#rest-and-downtime-actions) are written with **primitives, not a handler**.

**Gates.** A rest choice's gates (an effect or feature held or not held, a resource held or empty, a minimum Hope, zero Hope, a loadout
domain count) are leading `require` steps in the sheet actions' blocker order (`actionBlocker`), ahead of the choice's uses, costs and
steps. The rest dialog hides a choice whose `require` fails (`restRuleBlocker`). Unlike a sheet action, a feature gate reads
`hasFeature`, not the sheet button's own feature list, and no gate is a rule condition (a rest choice's condition skips silently; it
never hides). A choice on a consumable has no automatic consumption: the rest consumes only through `consumeItem`.

**`consumeItem`** is a trailing `consumeItem {amount: 1}` step after the choice's own steps, on `rest.started` (extra-move), `rest.move`
and `rest.completed` choices of an item or consumable source. A move choice that reports nothing (a `bonus` or an item alone) adds no
line (`runRestRule` `quiet`, used for `rest.move` choices). A second `consumeItem` of one stack (both Sweet Moss switches on a single
moss) fails the rest with "None left"; nothing changes.

**Minimum Hope.** A choice applied after the moves that requires a minimum Hope as the rest started is a `branch` on
`event.rest.start.hope >= N` around the choice's steps (its costs and item included) whose else reports "requires N Hope; skipped."
(the line reads "<source>: <label>: requires 6 Hope; skipped." for the Hopekeeper Locket); the blockers stay outside the branch. At 0
Hope the switch is offered and reports the skip (the cost is not checked while the minimum is unmet).

**Move modifiers** (always on) are automatic rules `rest-modifier-<n>` on `rest.move`, labelled "Rest move benefit" (the line is
"<source>: Rest move benefit: ..."), whose `restConfig` carries `move`, `rest` and `bonus`. A modifier for an ally is the rule
condition `event.rest.ally`; the rest reads a rule's condition for its `bonus` as the move starts (a bonus under a false condition is
not added) and again as the rule fires. The automatic rules of a move run before its switched choices. A rest rule reports one line.

**A dice amount** (`clear 1d10 HP`, Sweet Moss) is a `roll` step and a `change clear` of `results.<as>.total`; when the roll is one die
with no bonus the rest records the die with the track it clears, so the rest card shows the recovery. The report line names what
changed; the die is in the rest's dice records.

Choices that change other characters' sheets (Recovery, Armorer) and a cast before the rest (Safe Haven) are described under
[cross-actor and post-rest moves](#cross-actor-rest-operations-casts-and-rerolls).

**Tests.** `rest-benefits.test.ts` checks each catalog entry (the dialog's moves, switches and slots, the report lines and the sheet
after the same picks and dice, switches on and off, short and long), each gate in the state that meets it and the state that does not on
hand-built sources, and the placement of `consumeItem`, the minimum Hope branch and the modifiers. Host:
`OnlineServerRestAndDowntimeTest` commits these rests and checks the status, stored tracks and inventory counts, and the refusal of a
Hope gain no picked move grants. These entries drive no host endpoint of their own; their rest runs in the browser.

### Resets and rest-coupled state

Resource resets, session-start rules and spellcast rest limits are expressed with resource resets, rules on host-produced events and
counters. The host produces the events `session.started` and `scene.ended`. No handler and no feature name is involved.

**Resource resets** (`ResourceDef`, one `resource` step each; the browser rest's `periodResourceResets` and the host's `resetPeriod`):
- A reset value with a floor is `reset.to = max(<floor>, <value or the initial value>)`, written unclamped and clamped by the rest's
  resource sync (`periodResourceResets`, "Period resets"). `rest-resets.test.ts` runs such sources through short and long rests over
  combinations of fixed values, trait totals and floors.
- A session resource is `reset {per: "session", to: 0}`, or `to: <amount>` for a resource the host sets to that amount at a new session.
  A resource has one reset period.
- Hope gained at a new session is a rule `session-hope-<id>` on the event `session.started` (no activation, no condition) whose single
  step is `change {track: hope} gain` of the pool's value. Hope is capped by its slots.

**Host producers.** `SceneService.resetPeriod` (the DM's scene end and new session), for every non-disabled character with a saved sheet:
(1) runs the events `scene.ended` (a new session ends the scene too) and, for a new session,
`session.started` (`PassiveStatFold.runHostEvent`): the automatic rules of active runnable sources whose condition holds, in source and
rule order, with `change` steps of a core track (`hope`, `hp`, `stress`, `armor`) or a shared pool (amounts evaluated in the source's
scope, pools clamped to their capacity) and `report` steps; any other step, a local resource and an expression resource reference fail
the rule visibly ("cannot run on the host" in the session message), and a source that cannot run (invalid automation or saved state) that
holds a rule of the event is reported the same way; (2) resets the resources whose `reset.per` is among the event's periods (`scene`; a
new session also `session`), pools and local resources (`PassiveStatFold.periodResets`, the Java twin of `periodResourceResets`), after
the events, since a rule reads the value a reset clears. The message lists them with the character ("reset <pool> to <n>", "gained n
Hope"). The browser never runs these events (it has no producer for them), and a rest never resets a `session` resource.

**Group room.** A period reset clamps each pool to its own maximum and then the group room once over every reset value, in resource order
(`PassiveStatFold.clampGroupRoom`, as the browser's `sharedPoolInitials` does after `periodResourceResets`): two pools of one group reset
to 2 from 5 and 0 both hold 2 (`HostPeriodResetsTest`, `rest-uses-and-resets.test.ts`). The resets are evaluated before the event rules;
when one cannot be evaluated the event rules are skipped for that character (no Hope gain that the next reset would repeat), a change that
moves nothing prints no line, and only a local resource whose value changes is saved.

**Spellcast rest limits.** A domain card or grimoire spell with a limited use and a whole Spellcast difficulty that spends its use on a
successful cast has an automatic after-roll rule `rest-use` on the roll of its own name (`card:<name>`: a duality Spellcast roll that is
not a reaction and is critical or reaches the difficulty; a spell that spends its use on every attempt runs on every such roll) with the
step `use {counter: "source"}` and no report, and `presentation.spellcastCounter: "source"`, an automation presentation field naming a
declared counter (code `reference` otherwise, in both validators, the shared conformance fixtures): the sheet's prose Spellcast roll
button is disabled while the counter has no use left, and outside the active loadout (the sheet's own gate). The roll is sent first; the
host does not re-check the use (no round trip before a roll, no anti-cheat check). A grimoire spell's rule carries the spell's own name
(the loader passes it as the entry name, so the rule matches the spell's `card:<name>` roll tag). Examples: Teleport, Pass Through and
Plane Gate (Book of Homet), Runic Lock (Book of Vagras).

**Tests.** Browser: `rest-resets.test.ts` (the limits and pools of each period over rests and the host's scene end and new session, on the
sheet of test catalog sources the host tests build; the long-rest loss before effect expiry; reset values over rests),
`rest-uses-and-resets.test.ts` (`rest-use` on success, failure, critical and reaction rolls, the blocked button and its refresh by a long
rest, grimoire spells). Host: `OnlineServerRestAndDowntimeTest.sceneEndAndNewSessionResetTheLimitsAndPoolsOfTheirPeriods` and
`HostPeriodResetsTest` (the event producer, the period resets, the visible refusals), on a sheet of test catalog sources
(`PeriodResetSheets`); through real batches: `OnlineServerRestAndDowntimeTest.aRewardPoolIsExclusiveAndUnspentDiceBecomeHopeOnNewSessionOnly`,
`aCommunityPoolIsGainedUpToTheLevelAndClearedAtANewSessionOnly`, `spellcastRestUsesCommitThroughTheBatchAndCannotBeSpentTwice` and
`OnlineServerFeaturesTest.aCriticalTokenCardGainsATokenOncePerCriticalSpellcastRoll`.

Cross-actor rest operations, the pre-rest cast, effects with rest declarations, the rest report reroll and `refreshUses` are described
under [Cross-actor rest operations, casts and rerolls](#cross-actor-rest-operations-casts-and-rerolls).

### Cross-actor rest operations, casts and rerolls

Rest moves that act on other characters (Armorer, Recovery), a cast before the rest (Safe Haven), the reroll of a rest report's die
(Duneborne's Oasis) and the refresh of other sources' uses (Cockerel Claw Tea) run on four reusable extensions, with **no handler or
feature name**.

**Cross-actor rest operations.** A rest rule (a rule on a rest event or a downtime action) may act on other characters with the
runtime's own steps: `selectTargets` (`all`, or one prompted step per rule, which the rest dialog asks while the choice is on:
`restTargetQuestion`, answered by `RestOptions.targets` keyed by the choice ID), a `forEach` over the chosen targets and, in it,
`change` of a core track (`hp`, `stress`, `armor`, `hope`; the healing floor of the target's copy kept) and `applyEffect` with
`target: locals.<item>`. The rest run (`rest-rules.ts`) stages them on copies of the other characters' host-linked snapshots
(`linkedActors`, see [Host-linked actors](#host-linked-actors), passed as `RestContext.actors`; the resting character is never a
target: `includeSelf` and a target filter fail the rest visibly) and records them as the runtime records them
(`change {resource: {resource: {actor, track}}, requested, amount, before, after}`, `applyEffect {holder, id, source, effect, params}`
with the `removeEffect`s its stacking makes on that copy). `RestResult.allies` lists them by rule run (`source`, `kind`, `name`, `rule`,
`label`, `operations`); a later rule reads the copies as the earlier ones left them. A rest with such operations is committed through the
host's rest request, whose `result.allies` `resolveBoneValorRest` applies (`applyRestAllies`) to the other characters' saved sheets in the
rest's transaction through `AutomationBatch` (version 1, the resting character as actor, the source records `expected` as the rest's own
sheet holds them), so a change staged from a stale copy answers 409 ("The resource changed while this workflow was running"), and nothing
of the rest is saved. The host accepts a run only from a rest rule of a source of the resting character that declares the step with a
`target` (403 otherwise) and refuses an operation on the resting character itself (400). A cleared character's armor reacts to the clear:
its `armor.cleared` rules run in the batch (the target armor clears of [entry-level armor rules](#armor-clears-ally-damage-offers-and-roll-records); their lines join
the rest report). The rest dialog also runs the resting character's own armor's `armor.cleared` rules for its own Armor clears (see
[armor clears in a rest](#use-restores-claimed-pool-bindings-and-displayed-values)). `handleFeature` answers a batch rejection with its status. An ally whose armor has no marked
slot is listed with 0.

**Pre-rest cast (`restConfig.cast`).** A `rest.started` choice may name an action rule (action timing) of its own source (code
`reference` otherwise; `context` on another rule kind; TS and Java validators, JSON Schema, the shared conformance fixtures). While the
choice is on, the rest dialog runs that rule and commits it as the sheet's button does (`RestDialogAutomation.cast`, `runSourceAction`),
then resolves the rest on the refreshed sheet; the choice must no longer be offered then (the effect it excludes is held), else the dialog
stops with "<source> was not granted. Reopen downtime after the sheet refreshes.". `resolveRest` refuses a rest whose selected choices
still include one ("Cast the selected <source> before resolving downtime."). The cast is an ordinary batch, so its effect, costs and
report (with its invitation) are the action's; no host round trip precedes a rest die.

**Effects with rest declarations.** An effect's automation may carry a passive `restConfig` rule (`extraMoves`/`longMovesInShort`,
choices, modifiers) as a source's automation does; the rest dialog (`passiveRestRules`) and the host's rest check
(`BoneValorRules.longMovesInShort` of the effect's automation) read it. Recovery's effect, which lets its holder take a long-rest move in a
short rest, lasts until `rest`, so the rest that takes the long move ends it.

**Rest report reroll.** The event `rest.reported` (scope `event.rest.kind` and `event.rest.die {index, expression, value}`; optional
only, code `trigger`) is offered on each unused die of a public short-rest report (`ChatMessage.restDice`), for every character of the
viewing player whose active source has such a rule and can use it (`restRerollButtons`, `rollbuttons.ts`). Its step
`rerollRestDie {keep: "higher"}` (only in a `rest.reported` rule, code `context`) rolls the die's dice text on the sheet and emits
`{type: "rerollRestDie", source, die, expression, previous, rolled, kept}`; the sheet adds the report (`message {id, ts}`) and commits it
through the batch. `AutomationBatch` accepts it only from a run of a `rest.reported` rule of that source that declares the step (403),
once per batch and not beside a posted roll or claim; the host (`handleAutomationBatch`) loads the report (a public short-rest report of
this hosting session), refuses a die already rerolled or no longer showing `previous` with that dice text (409), and applies the kept
value with the shared `applyRestDieReroll`: the report line, the die's recovery and the resting character's track (its sheet joins the
transaction), then posts the reroll's report lines after the run's report and broadcasts the edited report. The rule's `use` spends the
source's use (the catalog's `rest-reroll` rule: `use {counter: "source"}` for a limited source, then the step).

**`refreshUses {through: "short" | "long"}`** (an action rule or a rest choice, code `context`; on a rest choice the rest dialog runs it
on the rest's copy of the sheet, `usage` entries included): the runtime clears, in the run's staged state, every counter of the periods
`shortRest` and `rest` (`long`: also `longRest`) on every other source of the acting character (legacy mirrors included), and emits
`{type: "refreshUses", source, through, refreshed}`; the report line is "refreshed N limited feature uses as if after a long rest" (or
short). Refreshed uses count the spent uses of sources the sheet holds; the host clears `usage` entries of sources no longer on it
either way. The host applies it to the `usage` map and the saved counters (`SavedAutomationState.resetCounters` with the running source
kept) only from a rule that declares the step with that period (403). In an action rule it comes after the action's cost and uses and
before its other steps.

**Hope gained in a rest.** `BoneValorRules.validateRest` bounds the Hope a committed rest may gain by Prepare only, unless the resting
sheet holds a rest rule (a rule on a rest event, or a downtime action) with a `change` that gains the character's Hope, or active armor
whose `armor.cleared` rule gains Hope (`restGrantsHope`). For such a sheet the host checks only that Hope stays within its slots (the
rest's own result is trusted: no anti-cheat checks); it does not bound the gain by the rules' declared amounts, which may be expressions or
depend on picks and switches the host does not re-evaluate. A sheet without such a rule keeps the Prepare bound.

**Offline.** Without host-linked copies of other characters, a rule that selects every other character finds none and its line says so
("<source>: <label>: no other characters available"), so the player sees the allies were skipped; a prompted ally choice offers nobody
and keeps the rest disabled while it is on. The other characters are those with a host-linked copy (an active character with a saved
sheet), and offline a rest changes no other character.

**Report lines and order.** Ally lines follow the rest report (`Armorer: Rest move benefit: Bo: cleared 1 Armor Slots`, `Recovery:
...: spent 1 Hope, Cy: gained Recovery`). Recovery's Hope is paid on the rest's own sheet before the rest's resets; Hope is not reset by a
rest. The ally choice is a target question (one select).

**Tests.** Browser: `cross-actor-rest.test.ts` (Armorer's repair in short and long rests, the gates and sheetless actors; Recovery's
switch, target question, operations and the ally's long move in a short rest; Safe Haven's switch, slots, refusal before the cast, the
cast's operations and the extra move; the tea's refresh and the counters it keeps; Oasis's rule and operations),
`downtime-actions.test.ts`/`rest-benefits.test.ts`, the shared conformance fixtures. Host: `OnlineServerRestAndDowntimeTest`
(`allyRestCardsPayTheLongMoveOnceRepairNamedAlliesAndRejectDuplicateCommit`: the ally's armor and effect, the stale copy 409, the
undeclared 403, the self 400, the duplicate commit; `aRestDieRerollChangesAnAlliesRestDieThroughTheBatchAndRefusesARerolledOrStaleDie`;
`aShelterCastCommitsThroughTheBatchAndItsEffectGivesTheRestAnExtraMove`; `aRefreshingTeaRefreshesTheOtherSourcesRestUsesThroughTheBatch`),
`RestDieRerollTest` and `BoneValorRulesTest.aRestRuleThatGainsHopeLiftsThePrepareBound`. Additive wire change (a batch operation, a rest
result field and a trigger event, sent by the browser its host serves): `OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION` are
unchanged.

### Death moves

Death moves cover `deathMove` declarations and actions, the Doomsday Potion and the host-written death state of the Unconscious and
Spectral Form effects. The death resolution is code-owned (browser `death.ts`/`death-view.ts`, host `DeathMoves`, `handleDeathMove`,
`normalizeDeathChanges`): sources configure it with one reusable step, and the Doomsday Potion runs on primitives. No handler and no
feature name is involved.

**`deathMove`, two forms** (`schema.ts`, the JSON Schema, both validators, the shared conformance fixtures):

| Form | Contract |
|---|---|
| `deathMove {kind, moves?, bonus?, counter?}` | A death-move declaration, directly in an unconditional passive rule, at most one per source (codes `context`, `duplicate`). `kind` is one of `hopeBonus`, `hopeSpend`, `mask`, `undying`, `spectral`, `egg`, `battleHardened`, `unbreakable`, `lifeWard`; `lifeWard` is declared only by an effect, every other kind only by a source (code `context`). `counter` names a counter of the same source with a literal maximum (codes `reference`, `value`) whose use the host spends when the option is used; a `hopeBonus`, `undying` or `lifeWard` declaration has none (code `value`). The host's death resolution reads it in `DeathMoveService.deathSources` (the catalog copy when a compendium folder is set, else the row's stored copy; Copycat's borrowed card too), which builds a `DeathMoves.Source` from it (`DeathMoves.source`) for the options, bonuses, alternatives, rolls and recovery. A source copy the host cannot validate is left out with a note: its validation problem is listed with the death-move options (`DeathMoves.options`), its own move is refused as unavailable, and every other move stays available. |
| `deathMove {move}` | A death-move action, directly in an action rule of timing `action` (code `context`), without the declaration fields (code `value`). Its button opens the core death-move dialog with `move` chosen (`AutomationSheetOptions.deathMove`); the run itself never executes it (the runtime fails it with code `interaction`). The button's availability: `RuntimeContext.deathMoveAvailability` (the sheet's `deathActionBlocker`: every HP permanently marked, or not every HP marked or a Risk It All recovery pending) before the uses, then a `use {deferred: true}` of the source's limit (blocked while it is spent, spending nothing). |

**Uses.** A death-move source with a limit (Blessed, Battle-Hardened) declares counter `source` and names it in its declaration.
`DeathMoves` checks and spends it in the source's saved automation state (`automationState.sources[<instance>].counters.source`). A
source that has no record yet (an older sheet: no record, or a legacy mirror) reads its `usage[<key>]` entry, which the browser seeds the
record from on its next sync, and a use the host spends seeds the record the same way. A row without an instance ID keeps its use in the
`usage` map.

**Host-written death state.** `unconsciousHp`, `spectralHp` and `phaseMovement` are written by the host on the Unconscious and Spectral
Form effects its death moves create (`DeathMoves.take`) and read by `DeathMoves.sync`, `normalizeDeathChanges` and
`MoveValidator.phaseMovement`. They are code-owned core state, not fields of an authored effect (an authored effect phases with `tokenMovement {phase: true}`): only the host creates those effects, as
with the other host-written fields of [DM custom effects](#dm-custom-effects) and [multi-target dice](#multi-target-dice).

**Life Ward.** The Life Ward source declares nothing itself. Its action is `selectTargets {from: allActors, includeSelf: false, max: 1}`
(another character with a saved sheet, offline ones included) and its ward effect has stacking `replaceSourceEverywhere` (a recast
replaces the same source's ward of the caster on every character) and a passive `deathMove {kind: "lifeWard"}`. `DeathMoves.isLifeWard`
reads that declaration of a held instance (or the retired v1 `lifeWard` flag), so the host's `normalizeDeathChanges` consumes the ward at
the holder's full-HP death trigger (1 recoverable HP cleared instead of a death move) and `removeLifeWards` ends the caster's wards on the
caster's long rest (by `sourceActorId`).

**Doomsday Potion** (`doomsday {effect}`): `let` the Hope slots (`actor.tracks.hope.max`) and the marked Hope; `roll` the slots' d12s
twice (a slot reads its own first die and, while marked, its second: 2d12 keep the higher); `forEach` finds the first 12 (`minOf`); a
second `forEach` reports each slot up to it and, at the first 12, clears every recoverable HP (`change clear hp all`, the healing floor
kept) and all Stress and applies the effect; then one scar per slot before it is marked on the `scars` core track (which crosses out Hope
slots and lowers Hope above them; the host's `DeathMoves.sync` runs after the batch's scar change). The report is explicit. All dice are
rolled at once: the dice past the first 12 are rolled but never read or shown, and each slot's result is independent.

**Mask.** A Mask kind's token gain action asks for the table confirmation through `presentation.confirm`.

**Tests.** Browser: `death-moves.test.ts` (the Doomsday Potion with fixed dice, the death-move buttons, blockers and dialog move on the
rendered sheet, the declarations, the Mask confirmation, Life Ward's targets and ward). Host: `AutomationBatchDeathItemsTest` applies
batches of the same mechanisms, built from test catalog entries; `DeathMovesTest` and `DeathMoveSourcesTest` (the moves, uses, a use
recorded in the `usage` map, a copy the host cannot validate, `isLifeWard`); `OnlineServerDeathMovesTest` drives the death moves over
HTTP, including `lifeWardMovesOnRecastEndsOnTheCastersLongRestAndSavesAtLastHp`.

### Creation, burden and import

Character creation, level-up, the Demiplane import, the hands check and the known-stance list read code-owned declarations of a source's
automation: the `creation` and `ignoreWeaponBurden` steps and the martial stance declaration. The Demiplane equipment aliases are catalog
data.

**`creation` and `ignoreWeaponBurden` steps.** Both are code-owned declarations read without running the rule, like `companion` and
`unarmoredBase`. `{type: "creation", hp?, stress?, evasion?, domainCards?, experienceBonus?, domains?}` (at least one field; whole numbers
from -100 to 100, up to 32 domain names): the starting HP, Stress and Evasion the source adds, the change of the starting domain cards and
Experience bonus, and extra domains for the card pool. `{type: "ignoreWeaponBurden"}` (Combat Training): two-handed weapons use no hand.
Each sits directly in an unconditional passive rule (catalog rules `creation` and `ignore-weapon-burden`), at most once per source, in a
class (including subclass), ancestry, community or transformation entry and not in an effect (`context`; `duplicate` for a second one; the
shared JSON Schema and the Java validator say the same, the shared conformance fixtures).

**Readers (`creation-declarations.ts`).** `creationGrant`, `ignoresBurden` and `stanceCatalog` return the declaration of one automation
object. The creation allowances (`creationAllowances`, the Mancer's card, Experience and domain steps, the build), the ancestry swap
(`rules.ts`), the testing builds, `creationIgnoresWeaponBurden`, the sheet's hands check (`ignoresWeaponBurden`, `handsUsed`) and the
Demiplane import read them. The host reads none of them (it never builds a character); it validates and stores the steps.

**Martial stances.** A source declares its stances with the passive state `knownStances` and the shift action's `choose` (`as: "stance"`,
one option per stance whose condition carries `actor.tier >= <tier>`) with one `setMode` of group `stance` per stance. `stanceCatalog`
reads that shape back: the options in order (a stance an action lists twice, as Stance Fighter's flow shift does, counts once), the tier
of the condition (1 without one, with a console warning: an option without `actor.tier >= N`, a source with `knownStances` but no `stance`
choice, or a stance without its `setMode` is reported once, never read silently differently), the stance's `setMode` effect (its text is
the stance text) and `chooseTrait` when the branch that shifts into it first asks for a `trait` choice. A source without the
`knownStances` state has no stances. `martialStances` (the known-stance dialog list, the testing builds), `levelUpStances` (including a
multiclass Martial Artist foundation), the creation and level-up validation, the Mancer steps and the Demiplane import use it.
**Where the list is saved.** `setKnownStances` writes the sheet's `knownStances` and the `knownStances` state of every source that
declares stances: a saved automation record is authoritative once it exists (a sync only seeds absent slots), so a level-up (or a testing
build) that wrote only the sheet list would leave the shift action's choice at the old stances. A new character's record is seeded from
the sheet list by the sync after the build, as for the element choice. A source shifts through its own action, whose choice lists the
known stances of the character's tier.

**Demiplane aliases.** A catalog entry may list `aliases` (other spellings of its name). The import matches equipment by its exact name
first and then by an alias, case, spacing and apostrophe-insensitively; two entries for one spelling are refused as ambiguous. `aliases`
is declared on the catalog entry in the shared JSON Schema (at most 32 nonblank names, checked by both validators, the shared conformance
fixtures). The import knows no spelling of its own: the shipped rope entry lists "50ft of rope" in its `aliases`, and an entry without
that alias does not match it.

**Inventory items.** The only producer of a step `{op: "inventory", itemId}` is the host's foraged-item claim of a rest, a chat benefit the
host builds itself. A chat benefit or claim rule has no step that adds an inventory item and the host batch has no such operation.

**Tests.** Browser: `creation-and-stances.test.ts` (the validator contexts, every class against every creation-granting ancestry, the
subclass foundations and the Warrior, the stances, creation and level-up validation and results, the saved state, the known-stance list)
and the Demiplane and alias tests in `demiplane.test.ts`. Host: the shared conformance fixtures (`CatalogSourcesConformanceTest`).

### Ancestry choice

An ancestry choice (the Shapeshifter transformation's Change Shape and Only Skin Deep) runs on **primitives, not a handler**: `choose`
steps over two ancestry catalog collections and one core-owned step.

**`replaceAncestry {ancestry, feature}`** (strings or string expressions; action rules only, code `context`, `replaceAncestry requires an
action rule`; it binds nothing) replaces the acting character's ancestry with `ancestry` (a served ancestry name, or the character's own
`character.ancestry`, which may be a mixed "A / B") keeping only its feature `feature`. It is code-owned (`replaceAncestry`, rules.ts):
the heritage rows whose source starts with "Ancestry - " become the kept feature's row (`toFeature`; a row of the same name keeps its
instance ID), the effects whose source is a feature the character loses (or starts with "<feature> - ") end, the HP, Stress and Evasion
creation grants of the old rows (`creationGrant`, creation-declarations.ts, on the host `AncestryReplacement.grant`: the `creation`
declaration, see [Creation, burden and import](#creation-burden-and-import)) are reversed and those of the new row applied (slots
clamped to 1..total, marks to the slots), and `ancestry`, `ancestryFeature` and a testing build follow. The runtime refuses a feature the
served catalog does not offer for the ancestry (`value`, "Choose a valid ancestry and feature.") and a second replacement in one run, and
emits the batch operation `{type: "replaceAncestry", source, ancestry, feature, from: {ancestry, feature?}}` (`from`: the ancestry and
kept feature the run read). The host (`AutomationBatch`) accepts it only from an action rule of the run's own source that declares a
`replaceAncestry` step (the source's rules as the host reads them, as for a `helpAlly` step; otherwise 403 "This rule cannot replace the
ancestry.", so no other source sidesteps the testing-character save check of `CharacterSheetRules`), refuses it in a claim, twice in a
batch and when `from` no longer matches the saved sheet (409, "The character's ancestry changed while this workflow was running."), and
`handleAutomationBatch` replaces the rows from its own served ancestry catalog in the batch's transaction (`AncestryReplacement`, the
same rules; a new row gets its instance ID as a hydration assigns it). The report line is "changed ancestry to <ancestry> - <feature>".
Additive wire change: `OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION` are unchanged (an older host refuses the unknown
operation visibly).

**Expressions.** `ancestries()` (the served ancestry catalog's entry names, at most 1000) and `ancestryFeatures(ancestry)` (the features a
character may keep, `ancestryFeatureChoices`: every feature of one ancestry, the first of A and the second of B for a mixed "A / B";
empty when not served; at most 64) are bounded string collections for `choose.optionsFrom`. The sheet supplies the served catalog
(`sheetContext` option `ancestries`; the sheet loads it before it runs a rule that reads it, `readsAncestryCatalog`); elsewhere they fail
`reference` ("The ancestry catalog is not available here"). Both are outside the host evaluation subset (`HostSubset.EXCLUDED_FUNCTIONS`).
`character` has `ancestry` (the sheet's ancestry text) and `ancestryFeature` (an optional string, absent while every feature is kept),
in both validators, `evaluate.ts` and `SheetQueries.characterOf`. Conformance fixtures: the shared cases of validation-conformance.json
and the `character.ancestry`, `character.ancestryFeature`, `ancestries` and `ancestryFeatures` cases of evaluation-conformance.json.

**Rest choices.** The rest dialog asks a downtime move's choices with the [rest questions](#mutagens-locked-hp-and-party-downtime) (`restQuestions`,
`RestPick.choices` by each step's `as`), which read a `choose` as the runtime reads it (`ruleChoice` in runtime/): explicit options or
`optionsFrom`, each question read with the answers before it, so Change Shape asks the features of the ancestry its first answer chose.
The questions of a later move are read on the sheet as the earlier moves of the rest leave it (Only Skin Deep after Change Shape). A move
that reads the ancestry catalog asks once the dialog loaded it (`RestOptions.ancestries`), which the rest passes to `runV2Move` for
`replaceAncestry` on its copy of the sheet. A rest that changes the ancestry is committed through the host's rest request
(`restChangesAncestry`), so the host's save check ("Free class and heritage changes require a DM-marked testing character.") refuses it
in the dialog, visibly and changing nothing, instead of a background save that would leave the refused change on the open sheet.

**Presentation.** The ancestry and its feature are asked one after the other with the generic selection dialog. The rest reports one
line, "Change Shape: Change ancestry and choose a feature: Used a downtime move: <ancestry> - <feature>". In Online Play the sheet action
commits through the batch, which the host applies.

**Tests.** `ancestry-replacement.test.ts` runs the runtime and the rest on Shapeshifters of test ancestries (single and mixed ancestries,
HP, Stress and Evasion grants, a lost feature's effect, Only Skin Deep after Change Shape in one rest), checks the options offered, the
report lines, the batch operations and the sheets, and the batches the sheet actions build. `AncestryReplacementTest` builds its own
batches from the test ancestry "Test Shape Change" and applies them on the host (`AutomationBatch` and `AncestryReplacement`; stale,
repeated and unknown choices, a source or rule that does not declare the step, a `creation` declaration);
`OnlineServerSheetsTest.shapeshifterAncestryReplacementCommitsThroughTheBatchAndSurvivesHydrateThenSave` commits the batch over HTTP,
then hydrates and saves the sheet back unchanged and keeps the replaced ancestry.

## Resources and state

### Consumables and tokens

Consumable portions, layer rolls and chosen amounts use existing primitives:

- **Portions** (consumables only, sheet actions only, a pool the item declares). A unit is kept while the portion pool is above 0
  after the action was paid and used up when the pool is empty; using up a unit (by any action that does not keep the item) first
  refills every portion pool of the item's actions to its initial value, then drops an emptied stack. The action is a `branch` on
  `resources["<pool>"] <= 0` around `change set <pool>` (one per portion pool, to the pool's initial value) and `consumeItem`; an
  action without portions runs the refills and `consumeItem` unconditionally, an action that keeps the item neither. The pool
  writes and the quantity change are operations of the action's one [host batch](#host-batch-transactions), so they commit (or
  are rejected as stale) together. The host's `consumeItem` leaves the row at quantity 0, which the sheet shows as "None left".
- **Layer rolls** (a host-run action without an action roll). The run rolls `resources["<pool>"]` d6 with a `roll` step, clears one
  layer when any die is 5 or higher (reporting "Attack fails; one layer is destroyed. N layers remain.") and every layer otherwise
  ("All dice were 4 or lower: take the damage and <required effect> ends."), and has an empty-pool blocker. The effect that carries
  the layers ends through its token-resource condition (`while resources[pool] > 0`, [effect lifecycle](#effect-lifecycle)).
  The roll is a `roll` operation of the batch, shown with the action's report in the commit that writes the pool: the result
  decides the pool, so the roll and the change are one host transaction (nothing waits on the host before a visible roll).
- **`selectedAmount`** is set by the sheet and the host to the chosen amount, replacing any authored value; a rule reads the chosen
  amount as `results.amount`.
- **Spent tokens** (Unleash Chaos): a cast that spends tokens records the spent count on its own roll with `requestRoll.record`,
  and the damage rule reads it for exactly that roll with `rollRecord` (see [the record primitive](#armor-clears-ally-damage-offers-and-roll-records)), so a
  later cast does not overwrite it.

### Persisted automation state

Generic source-namespaced state is stored on the saved sheet as `CharacterSheet.automationState`,
implemented in `web/src/daggerheart/automation-state.ts`. It is a persisted, validated mirror of
legacy feature state. The v2 runtime reads a copy of its `sources` and returns staged non-legacy records. Sheet
surfaces pass them to an injected commit callback.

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
- **Per-source map overflow.** A source's `resources`, `counters`, `state` and `modes` maps hold at most
  `MAX_STATE_ITEMS` (1000) entries, exactly as validation allows (1000 is valid, 1001 is not). When a refresh would write
  more (a v1 mirror with more slots, or a v2 source whose absent declared slots would push the record's map past the limit),
  `syncAutomationState` writes nothing: the whole saved state is kept unchanged and it returns a problem naming the source,
  the section, the needed count and the limit (`Automation state was not updated: <source> would need <n> saved <section>
  entries, more than the limit of 1000. ...`). Nothing is truncated or silently skipped. The caller shows it like the source-limit
  problem. The host validates the same bounds in `SavedAutomationState.valid` (maps and entity lists of 1000, 5000 sources),
  so it too preserves such state unchanged; both sides have boundary tests (`automation-state.test.ts`,
  `SavedAutomationStateLimitsTest`).
- Invalid state, or state with a newer `version`, is preserved unchanged and not refreshed.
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

**Legacy mirror.** For a v1 source, its legacy sheet fields are authoritative and are kept. Every normalize, load and save
refreshes the mirror:

- A v1 source's record is rebuilt with `legacy: true` from legacy fields; no record is written when it
  has no slots. A non-legacy record saved for a v1 instance is kept unchanged.
- A v2 source (own `rules`) ignores legacy-flagged records. Declared slots (unconditional top-level
  `resource`/`counter`/`state` declarations and `setMode` groups) absent from its record are seeded
  from the same legacy fields; existing values are never overwritten and no empty record is created.
- Records of absent instances are dropped if legacy-flagged and retained otherwise.
- A `usage` entry with the exact legacy key becomes counter `source`. `<key>:roll:<id>` becomes
  `option-<id>` and `<key>:mitigation:<id>` becomes `mitigation-<id>`. `<key>:action:<id>` is shared by
  v1 actions and roll triggers, so it becomes the counter ID of that shape: `action-<id>` for an ID in
  `actions`/`conditionalActions` (or an effect's `actions`), `trigger-<id>` for an ID in
  `rollTriggers`/`conditionalRollTriggers` (or an effect's `rollTriggers`), both when the ID is in both,
  and `action-<id>` otherwise. A v2 source is seeded from it into whichever of `action-<id>` and
  `trigger-<id>` it declares, so a limited roll trigger keeps its spent uses. v1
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

These legacy fields have no generic slot and stay legacy sheet fields: `companion`, the borrowed-card snapshot,
`witchTalisman`, Lunar Phases, the groups of v1 channel and beastform effects (a v2 instance carries its own
`Effect.group`, see [Effect groups and element choice](#effect-groups-and-element-choice)),
`permanentlyVaulted`, `resurrectionVaulted`, `transferClaims`, `featureRevision`, `vitalityRemoval`,
effect weapons, and effect resources whose IDs are not local IDs. Summons remain counted resources; no
legacy shape fills `entities`. Remove a legacy field only after its owner reads generic state and
migration/compatibility tests cover the removal.

The browser treats `automationState` as host-authoritative when merging save conflicts. The host
otherwise stores it as part of the opaque sheet JSON.

**Period resets.** Saved counters reset at the same moments as v1 `usage`, driven only by the `per`
each counter records (written from its declaration when a `use` spends it), never by a source's name:

| Event | Where | Periods refreshed |
|---|---|---|
| short rest | browser `applyRest(c, "short")` | `rest`, `shortRest`, `scene` |
| long rest | browser `applyRest(c, "long")` | `rest`, `shortRest`, `longRest`, `scene` |
| scene end (DM) | host `OnlineSessionServer.endScene` | `scene` |
| new session (DM) | host `OnlineSessionServer.newSession` | `scene`, `session` |
| v1 `refreshUses` action | browser `runAction` | `shortRest`, `rest` (and `longRest` for `"long"`) |

A refreshed counter is removed from its record (`resetAutomationCounters` in automation-state.ts, host
`SavedAutomationState.resetCounters`), as the `usage` entry is removed, so a counter spent under an earlier period recovers at
its next reset. Legacy mirror records are rebuilt from `usage` (the host refreshes them too); invalid or newer saved state is
left unchanged. The host counts refreshed v2 counters in the scene/session chat report and notifies the owner's sheets with
`sheetChanged`, after which they reload.

On a rest, v2 `resource` declarations apply `reset` and `loss` (`periodResourceResets` in runtime/, applied by
`applyPeriodResourceResets` in dispatch.ts): on a long rest each active source's resource with a `loss` loses it (floored at
0), before the rest ends any effect, so Wild Surge's zeroing and `effect.expired` consequences see the reduced value. After
the effects ended, every resource whose `reset.per` is among the rest's periods is set to `reset.to`, else its
initial value, floored at 0. A pool is written unclamped, and the rest's resource sync clamps it to its maximum and group room;
a local resource, which no sync re-clamps, is clamped to its maximum when reset. Local resources of every source are reset,
vaulted cards included; a shared pool is reset once per key by its defining active source, else by the last inactive source
sharing it. A value that cannot be evaluated is left unchanged. A resource whose `reset.per` is `session` is not touched by a
rest; the host resets it at a new session, and a `scene` reset resource at a scene end and a new session (see
[Resets and rest-coupled state](#resets-and-rest-coupled-state)).

### Shared and cross-source pools

This section defines how a resource that one source declares is read, spent or reset by another source (the sheet's
character-level `resources` map, for example Warlock Favor, Summoner circles and Assassin poison tokens), what the character
pools that no source declares (`scars`, `permanentHp`, `gold`) are, and how an external `@value` resource binding is expressed.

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

**Storage and identity.** A shared pool's value belongs to the character, not to a source: it lives in the sheet's
character-level `resources` map, the map v1 sources also read and write, under the pool's **key**. So v1 and v2 read and
write the same value, saved values keep their meaning with nothing to copy, and the saved shape is the plain `resources` map.

- The key is the pool ID, except for a Copycat borrowed card and its spells (`RuntimeSource.poolScope`, the legacy
  `Copycat/<card>/` prefix): a pool that the borrowed card or one of its spells shares is kept under
  `Copycat/<card>/<pool>`, matching the v1 prefix of the resources the borrowed card itself declares; every other pool the
  borrowed card binds is the character's.
- Any number of active sources may share one pool, for example two copies of an item or two features: they share one
  value. The last active sharing source in resource order **defines** the pool (label, initial value, maximum), as
  v1's `resourceDefinitions` keeps the last definition of an ID. Active sources and their order: equipped
  armor, weapons, features (with companion training and effect features), heritage, loadout cards and an available
  borrowed card, items with quantity, then the borrowed card and its spells again, then active effects; a source listed
  twice takes its last position. Spells of owned cards are not active and define no resources.
  `RuntimeSource.poolOrder` carries the position and `RuntimeSource.inactive` marks the rest.
- Reading returns the stored value; an absent (or `null`) value is the defining source's initial value. The stored value
  persists while no sharing source is active (it is never deleted), and reads keep returning it, but nothing can then
  change the pool: a change needs a definition for its maximum and fails with code `reference` and `Resource unavailable:
  no active v2 source shares the pool "<pool>"`, which is also the read failure when nothing is stored either.
- The runtime keeps the values in `WorkflowState.pools` (the sheet's finite `resources` values). Operations name the pool
  by key, `{resource: {actor, pool: "<key>"}}`, and only for the acting character; the host batch writes them into the
  sheet's `resources` map.
- **v1 readers see v2 values.** Because both use the same map, a v1 `@<pool>` value, `requiresResource`, `resourceEmpty`,
  `allResourceDice`, `tokenResource` or damage read after a v2 change sees the new value, in the browser and on the host.
  `syncResources` also stores the initial value of every pool an active v2 source defines that the sheet does not hold
  yet (`materializeSharedPools`), as it stores v1 resources' initial values. A v1 *cost or change* of a pool that only
  a v2 source declares has no v1 definition and reports `Resource unavailable: <id>`; and a v2 binding needs a v2
  sharing source, so a pool whose sharing sources are all v1 is unavailable to v2.

**External `@value` bindings.** A value that names another source's resource (a v1 `@<resource>` value such as Ghost's
`@summoner-circle-3`) is a `read` binding plus an expression over it, for example `bindPool {id: "ghosts", pool:
"summoner-circle-3", access: "read"}` and `modify {stat: "evasion", value: {expr: "min(resources.ghosts, 1)"}}`. Passive
folds resolve it the same way, so a pool that cannot be read becomes that source's problem row.

**Ownerless pools: `scars` and `permanentHp` are core tracks.** Neither has a declaring source: core rules read them
(the Hope slot count, the HP healing floor, death-move eligibility, the sheet vitals), unrelated sources write them
(death moves, the Doomsday potion, scar healing), the host owns `permanentHp` (it rejects client changes) and the
Online Play sheet-state messages carry both. Giving either an owning source would duplicate a field the core already
owns. So both are core tracks, `{track: "scars"}` and `{track: "permanentHp"}`, kept as the first-class sheet
fields `scars` and `permanentHp` (absent or `null` reads as 0, as everywhere in the sheet code; any other
non-number leaves the track out of the actor snapshot, so reading it fails with `reference`, in the browser and on the host):

| Track | `marked` | `max` | Operations |
|---|---|---|---|
| `scars` | `scars` | the Hope total (`hope.total` as a whole number, 6 when it is not a number, as `DeathMoves.hopeTotal`; browser, host evaluator and batch alike) | `mark` adds scars, `clear` heals them, `set` assigns them. Each scar crosses out a Hope slot: the Hope maximum becomes `total - scars` and Hope above it is lost; healing a scar grants no Hope. |
| `permanentHp` | `permanentHp` | the HP slots | Only `mark`. Marking also marks that many HP, never beyond the slots. Permanent HP is never cleared. |

Neither pays a cost (`spend` is rejected), `gain` is rejected as for HP, and a cross-actor `target` is allowed as for
the other tracks. The browser runtime and the host batch ([Host batch transactions](#host-batch-transactions)) apply the
same coupled Hope-slot and HP changes; the `change` operation itself carries only the track's own before/after values. After
any batch change of HP, permanent HP or scars the host runs its death-state follow-up (`DeathMoves.sync`, the counterpart of
the browser's `syncDeathState`): the HP floor holds, scars cross out Hope slots, and unconscious and spectral effects end
(setting `spectralBlocked`) when the HP they need is gone. The Doomsday Potion's rolls, healing floor and terminal outcomes
run on these tracks ([Death moves](#death-moves)).

**Unusable saved values.** A value in the sheet's `resources` map that is present but neither a finite number nor `null`
(`null` is what a NaN saves as, and reads as absent) cannot be read. It is kept unchanged, and
`automationMigrationProblems` reports every v2 source that would read it: a source sharing that pool, or a source whose
local resource would be seeded from it while its record does not hold the value yet (`The saved value of "<key>" (<value>)
is not a number, so its resource "<id>" cannot use it. ...`). `sheetSources` and the host fold show that problem and do
not run the source, rather than run it from its initial value; binders then find no defining source and fail visibly.
Repairing the saved value clears the problem.

**Host.** The Java validator (`AutomationValidator`) and the shared JSON Schema check `resource.pool`, `bindPool` and the
two tracks with the same paths and messages (shared conformance cases in `validation-conformance.json`). The host
evaluator reads `actor.tracks.scars` and `actor.tracks.permanentHp` (`HostActor`, read only when an expression reads
them; `evaluation-conformance.json`). `SourceAutomation.V2.declarations().bindings()` lists the bindings and
`Declaration.pool()` a step's pool. `PassiveStatFold` mirrors pool keys and namespaces, the active-source definition rule,
stored values and the unusable-value check (`host-stat-parity.json`). `SavedAutomationState` does not hold pools.
`AutomationBatch` accepts `{actor, pool}` resource references for the acting character and writes the sheet's `resources`
map; it applies the two tracks as above and rejects `spend` on them and any operation but `mark` on `permanentHp`. It also
marks HP, Stress and Armor upward on `change mark`, as the browser runtime does. The `pool` reference is an additive batch
field: a host without it rejects the batch with an actionable error, so it does not change `OnlineProtocol.VERSION` or
`RemoteCompatibility.VERSION`.

**Host pool-write validation.** Before it applies a pool operation, the batch asks
`PassiveStatFold.poolWrite(key, runningSource)` (through `CharacterSheetRules.poolWrite`, with the session's disabled actors,
on the acting sheet as the batch has changed it so far):

- The batch's workflow source (`source.key`) must be a *runnable* v2 source of the acting character (`sheetSources` on the
  host: valid automation, valid saved state, no unusable saved value) that shares the key (`resource {pool}`) or, while it is
  active, binds it with `access: "write"`, resolved with the runtime's key rules (`resolvePool`, including the Copycat
  `Copycat/<card>/` namespace). A v1-owned key, a key the workflow source does not declare, a read-only binding, a binding of
  an inactive source (a vault card) and a borrowed-card namespace the character does not have are rejected (400, "The
  workflow's v2 source does not share the pool ... or bind it with write access while active.").
- An active source must define the pool (the last active sharer in resource order), else the change is rejected as
  `Resource unavailable`, as the runtime fails it.
- The current value is the saved number; an absent or `null` value is the definition's initial value, evaluated on the host
  (the client's `before` is not trusted); a saved value that is not a number rejects and is kept. `before` must equal
  the current value (409 otherwise).
- Results are whole numbers from 0 to the pool's capacity: the definition's maximum, lowered by its group's remaining
  `groupMax` room (every other member of that `group` in the resources map, v1-defined ones included, each key once,
  by its saved value, absent counting 0, as v1 `resourceGroupRoom`). A gain sets
  `min(capacity, before + n)` (so it lowers a value above the capacity), `set` above the capacity rejects, and
  any other result above it may only fall.

Pool expressions (initial value, maximum, `groupMax`) are evaluated in the host evaluation subset with the host's derived
totals; one that cannot be evaluated rejects the batch with the evaluation message.

**Group caps and re-clamping.** The runtime enforces `groupMax` exactly as v1 `resourceGroupRoom`: a resource's
capacity is its maximum and the group maximum minus what the other members hold. A shared pool's members are every other key
of the character's resources map that an active v2 source (as a shared pool) or a v1 source (`RuntimeContext.legacyResources`,
built from v1 `resourceDefinitions`) defines in the same `group`, each key once (a pool shared by several sources, or also
defined by a v1 source, is one member; the v2 definition gives its group), by its stored value, absent counting 0; every
resource with the edited key is excluded. A local resource's members are its own source's local resources of that group. A
gain sets `min(capacity, before + n)`, as v1's `runAction` does, so a value above its capacity is lowered.
`materializeSharedPools`, which `syncResources` calls, also re-clamps every key a v1 or an active v2 source defines: the
stored (or initial) value is clamped to 0 and the current maximum, then to the room its group has left, in
`resourceDefinitions` order: a pool keeps the position where its ID was first declared (source order, then declaration
order) and takes its last definition's values. Only members that declare a `groupMax` take part in this sequential pass. A
pool whose values cannot be evaluated is left as it is. A key defined by both v1 and v2 takes the v2 definition's values. The
host batch computes the same room (`PassiveStatFold.poolWrite`). v1's own `resourceGroupRoom` and `summonLimits` count only
v1-defined members, so on a sheet mixing v1 and v2 members of one group a v1 dialog can offer more than the group allows
until the v2 re-clamp (the next `syncResources`) lowers it.

**Gold is a core track.** Gold has no declaring source either: it is the sheet's first-class `gold` field (coins),
edited on the sheet, transferred between characters and imported from Demiplane by code-owned paths, and v1 reads it
as a core value (costs, `amountAvailable`), never from the `resources` map. Giving it an owning source would duplicate a
core field, so it is the core track `{track: "gold"}`, read as `actor.tracks.gold.current` (no maximum; absent or `null`
reads 0, any other non-number leaves it out of the snapshot so a read fails with `reference`, as for scars). Like Hope it
holds an amount: `spend`, `gain`, `clear` and `set` apply, `mark` is rejected (validation, runtime, batch). The batch
writes the sheet's `gold` field as a whole number from 0 to 1000000000. Costs read "10 gold coins"; a short gold cost
disables the action button ("Not enough gold") and blocks with "Not enough gold (<n> coins needed)". The host batch keeps
tracks whole, so it rejects a change of fractional saved gold; both behaviors have tests. The browser validator, JSON Schema,
Java validator, host evaluator (`HostActor`) and batch carry it, with shared cases in `validation-conformance.json` and
`evaluation-conformance.json`.

**Roll-option selector identity.** The roll owner tags each applied roll option of a card, item or active effect,
v1 or v2, as `option:<legacy source key>[:roll:<option ID>]:<option ID>`: the legacy usage key of the source (`card:<name>`,
`card:Copycat/<name>`, `item:<name>`, `effect:<effect instance ID>`), `:roll:<option ID>` when the option has its own uses,
and the option ID, which is the rule's `presentation.optionId` (the v1 option `id`). A trigger selector
`on: "source:option:..."` of a card or item form (for example Signature Move's `source:option:card:Signature Move:signature`)
matches a roll carrying exactly that tag, as v1's `targets.includes(on)` does; the option keeps its identity through
`presentation.optionId`. A borrowed card's selectors are namespaced like their v1 form: Copycat's
`prepareBorrowedCard` (browser) and `CopycatCards.prepare` (host) rewrite the selector after `source:` exactly as they
rewrite a v1 selector string (`option:card:X:` to `option:card:Copycat/X:`, likewise `card:` and `featureAction:` tags).
Selectors for feature options (never tagged), effect options (the effect instance ID exists only at run time, so no catalog
can name it) and a `:roll:` part that names another option reject.

**Editable state fields.** `presentation.stateFields: [{state, label}]` on a source's automation shows each named
number state (declared, optional or not, at most once) as an editable whole-number field on the source row, after its
actions, shaped like v1's card number fields (`label.state-field` with an `input.state-field-input`). A blank value clears an
optional state; any other value that is not a whole number shows "Enter a whole number or leave the <label> blank." (or
"Enter a whole number.") and changes nothing. An edit commits through the ordinary commit path as a one-step rule of the
source (`stateFieldEdit`, rule ID `state-field`, the probe's pattern): a `setState` of the number, or `setState {clear: true}`;
it logs no report. Read-only sheets disable the field. The batch operation is `setState {source, state,
value}` or `setState {source, state, clear: true}` (additive; the host removes the saved value). The host accepts a state write
only on the batch's workflow source, which must be a runnable v2 source declaring that state (`PassiveStatFold.stateWrite`,
the same running-source shape as pool writes): `clear` only on an optional state, and a value of the declared type. The
rule ID `state-field` is reserved (both validators reject it in a catalog). The browser and Java
validators check the declarations, `clear` and the fields with the same messages (`validation-conformance.json`); the host
fold reads an optional state as an optional value (`OptionalStateTest`).

A state field may also name an `enum` state (optional or not), shown as a select of its values after a blank
"Choose your <label>" prompt (choosing the prompt changes nothing), and `once: true` (an optional state only, else validation
code `state`) shows the field as the read-only line "<label>: <value>" once the state holds a value. The edit commits
`setState` of the chosen value; the host checks it against the enum.

**Banish.** A domain card's editable "Banish difficulty" number (cleared by a blank value) is the optional number state
`banishDifficulty` with the state field "Banish difficulty"; the saved card field `banishDifficulty` is the reserved legacy
slot `state.banishDifficulty` (see [Persisted automation state](#persisted-automation-state)). The Banish roll (Spellcast-total
d20s, the highest stored on the card, "Banish difficulty: N.") is a self after-roll trigger: `require
actor.stats.spellcast >= 1` ("Banish requires a positive Spellcast trait to roll d20s."), a `roll` of that many d20s, a
`forEach` collecting the faces, `setState banishDifficulty` to the highest and a report. A trigger without the state on the
same source rejects. The roll runs in the browser under the batch's roll trust boundary
([Host batch transactions](#host-batch-transactions)) up to the runtime's limit of 1000 dice (independent of the host's
`online.maxDice`, default 100), and a missing Spellcast trait disables the button with the `require` message instead of
failing on click; the field's error names its label ("the banish difficulty"). These behaviors have tests. On the host,
`handleFeature` reads the source through `SourceAutomation` and refuses a v2 source explicitly (its actions apply through the
batch), so the host-run Banish roll runs only for v1 copies; `CopycatCards.preserveSave` lets a player edit a copied card's
difficulty field only for a v1 copy (a v2 copy keeps it in its saved state); the copied card's field itself is card data and
is kept for both.

### Dice pools

A dice pool (for example the Seraph's Prayer Dice) is built from reusable primitives only; nothing names a feature. The pool's dice
are effects: a roll applies one effect per kept die, each die carries its face as a saved binding, and spending or removing a die ends
that effect.

**Primitives.**
- `highest(number[], n)` (expression.ts, evaluate.ts, the host's `Expressions`/`HostEvaluator`, in the host subset, evaluation and
  validation conformance cases): the `n` largest numbers, largest first. A pool keeps the highest faces *sorted* (the die names, the
  vital box order and the "Available" line follow that order), which a keep flag on the roll's dice (in roll order) would not give.
- `forEach.index` (both validators, runtime, the host's `PassiveStatFold`): the item's zero-based position, for the die's position.
- Effect texts from bindings (runtime/ `fillBoundTexts`, also in the damage resolution and the rest executors): an effect with
  `bindings` fills its name and its own rules' labels and descriptions as it fills its text (see
  [effect tags and weapon expressions](#effect-tags-and-weapon-expressions)). The key stays literal: a die ends itself, so no rule
  names one die by key; validation checks each placeholder.
- `removeEffect {self: true}` (JSON Schema: `self` excludes `key`, `target`, `fromSource`; a step without `self` needs `key`): ends the
  running effect instance (the source `effect:<id>`) only, not DM-managed. A held instance is validated as a one-entry catalog, so
  validation cannot tell an effect's rules from a source's; the runtime (and the damage resolution) refuse it outside an effect (code
  `context`), the rest executor refuses it, and the host's watch rules never apply it (`isHostWatch`).
- `presentation.dicePools [{label, effect, face}]` (JSON Schema only; `face` a binding name): the pool's display. The sheet
  (`dice-pool-views.ts`, view.ts) shows, in the header vital box and on the feature's quick-access card, the held effects of key
  `effect` in effect order with their saved binding `face` and, as each die's controls, the die effect's own sheet action rules
  (`texts.button` text, the description as title, the label as accessible name, disabled with the rule's blocker), run and committed
  through `runSourceAction`; "No dice rolled" without dice. The dice are drawn at once from the sheet (controls disabled until their
  blockers are read), so a re-render never shows an empty box; the blockers fill only a box that is still current. Effects of such a
  key are left out of the effects list, its tab count and the effects panel (one rule, `isPoolDie`, for all three). The source names
  the pool, so the dice need no effect field of their own and the host validates them as any effect.

There is no `pool-<id>` state for a v2 source: the dice are the effects.

**Host.** No pool-specific host code: the batch applies the dice (`applyEffect` with the filled definition and `params`), the after-roll
rule's `rollModifier` is authorized by the die's own stored rule (see
[per-roll claims and audiences](#per-roll-claims-and-audiences)), `removeEffect` by ID, the Hope gain as any `change`, the session
use as any counter; a new session ends the dice by their duration and resets the use. `MitigationRules.legacyOption` reads a die's
option as any mitigation option (the reduction and the die's end are the browser's damage resolution).

**Tests.** `prayer-dice-pool.test.ts`: rolling (spellcast -1..4, with and without Devout, random faces, earlier dice replaced) gives the
report lines and dice (names, faces, order, duration) and the once-per-session blocker; the dice are runnable v2 sources with typed
bindings; another character's roll offers each die's trigger with its label and the click commits `removeEffect` of that die and
`rollModifier` of its face (another die of the same face stays); the pool display (header box, controls' text, titles and disabled
state, effects tab count), the Hope spend (Hope 0..6) and the removal; the mitigation (`computeDamage`/`applyDamage`, random dice and
damage); dice survive a save and load. Host: `OnlineServerFeaturesTest` (roll, second roll refused, spend on an ally's roll, a forged
roll change refused, Hope spend, new session) and `MitigationRulesTest` (reads a Prayer die option and validates the die with its
bindings).

**Limits.** A die's removal line in a chat report names the pool's key ("ended Prayer Dice"), not the die's name (the batch's
`removeEffect` carries the key). The pool rolls at most 100 dice (the `forEach` bound).

## Expressions

### Expression grammar, values and bounds

A literal string is always data. An expression is exactly `{expr: "<expression>"}`.
The parser produces an AST and checks types/references. `web/src/automation/evaluate.ts`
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
  fields `event.roll.{weaponName,weaponRange,ownWeapon,damageSource,spellCard,spellDomain,attackOutcome}`. After-roll contexts
  and `roll` outputs also expose `total`, `hasDuality`, `hope`, `fear`, `critical`, `outcome`, `successKnown`, `success`,
  `difficulty`, bounded `dice[] {face,sides,kept,source,pool}` and `faces` (every `dice[].face` in order, kept and dropped).
  Unknown success is not failure: use `successKnown` to distinguish it. Unavailable difficulty is represented by
  `successKnown: false`, `difficulty: 0`, `success: false`. Non-Duality results additionally have `hasDuality: false`,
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
- The rest events (`rest.started`, `rest.move`, `rest.completed`, `rest.ended`) provide `event.rest.kind` and
  `event.rest.start.{hp,stress,armor,hope}` (see [Rest and downtime actions](#rest-and-downtime-actions)); damage events
  provide `event.damage.{amount,severity,markedHp,type}`. `candidate` exists only in target filters,
  and `die` only in dice-edit predicates/value expressions. Additional event scopes include
  `rest.move` (`event.rest.move`, `event.rest.ally`), `damage.dealt` (`event.damage.amount/type`), `hp.marked`
  (`event.marked.{count,damage,stress}`, see [Effect lifecycle](#effect-lifecycle)), `action.used`, `attack.made` and
  effect lifecycle events. Unavailable contexts are validation errors.

Functions are `min`/`max` (2-16 numbers), `floor`/`ceil`/`abs` (one number), `clamp` (three numbers),
`count(array)`, `contains(array, element)`, `sum(number[])`, `minOf(number[], fallback)`,
`maxOf(number[], fallback)`, `highest(number[], n)` (the `n` largest numbers, largest first, equal numbers in their order; all
of them when `n` is larger; `n` a whole number, at least 0), `anyOf(boolean[])`, `allOf(boolean[])`, `first(array)`,
`at(array,index)`, `present(optional)`, `coalesce(optional,fallback)`, `entityStat(entity,key)`, `equipped(kind,id)`,
`hasCard(id)`, `inLoadout(id)`, `hasFeature(name)`, `hasSheetFeature(name)` (only the sheet's own feature list: no heritage,
companion training or effect-granted feature), `hasEffect(key[, includeProtected])` (`false` ignores DM-managed effects;
default `true`), `loadoutCount(domain)`, `cardCount(domain)`, `hasPool(id)` (an active source defines the character pool
`id`, a v1 resource definition or an active v2 shared pool; core tracks are never pools), `weaponDie(slot)` and
`lower(string)` (locale-independent lowercase, for case-insensitive comparisons).
`weaponDie("primary" | "secondary")` is the number of sides of the first damage die of the active weapon in that slot
(replacement weapons of effects included), or 0 when the slot is empty or its damage has no die; the slot must be a literal.
`weaponName(slot)` and `weaponRange(slot)` are the name and the saved range text of that same weapon, as optional
strings (absent while the slot is empty; the slot is a literal as for `weaponDie`). `hasEffectTag(tag)` is true while the actor
holds an effect carrying the tag (`Effect.tags`, see [Effect tags and weapon expressions](#effect-tags-and-weapon-expressions)).
`ancestries()` and `ancestryFeatures(ancestry)` list the served ancestry catalog for `choose.optionsFrom`, and `character`
also has `ancestry` and the optional `ancestryFeature` ([Ancestry choice](#ancestry-choice)).
`companionAvailable()` and `companionTraining(id)` read the companion lifecycle
([Companion lifecycle](#companion-lifecycle)).
`optionTag("<option ID>")` is the `option:` roll tag the roll owner writes for one of the running source's own
before-roll options (its `presentation.optionId`, a literal): `option:<legacy key>[:roll:<id>]:<id>`, as in the roll's tags
and `event.roll.dice[].option`. The run fails (`reference`) where no roll owner supplies the tag. It is outside the host
evaluation subset. Each `event.roll.dice[]` entry has `option`: the tag of the roll option whose contribution rolled
the die, `""` for every other die; `resource` (the pool named by the "Dice resource" note of the die's breakdown entry,
`""` otherwise); and `index` (the die's position in its roll's `dice`; computed when the expression reads it, not part of roll
data). `equipped` accepts `weapons`, `armor` or `items` and either one argument
(`equipped("armor")` tests whether any armor is active) or a stable catalog ID as a second argument
(`equipped("weapons", "catalog-id")`). Card/equipment IDs are optionally checked against supplied catalog ID sets.
`state`, `entities`,
`modes` and `character.{class,subclass,ancestries,community}` expose declared persisted data and
stable character identity. Feature/effect tests are explicit data references, never prose inference
or feature-name switches. Domain counts are case-insensitive: loadout-only (including the source when
applicable) versus loadout plus vault. `track("...")` and `resource("...")` require known literal keys
and return handles; the latter requires a declaration in the current source.

Structural and execution bounds are enforced by the shared JSON Schema and the v2 parser/validator
in `web/src/automation/`. The exported workflow ceilings are `MAX_EXPANDED_STEPS` and
`MAX_WORKFLOW_DEPTH` in `validate/`; other parser, JSON-size, collection and field bounds are
implemented alongside their validation logic. Boundary tests are the executable source for exact
numeric ceilings. When changing a bound, update its enforcing code/schema and tests together, then
update this reference if the supported input contract changes. Runtime handlers must enforce the same
execution ceilings; static validation cannot evaluate parameter-dependent values.

`choose` may use explicit `options` or a bounded `optionsFrom` collection with expressions for each
ID, label and optional condition. `choose`, `selectTargets`, `selectEntities` and `requestAmount`
accept expression-valued bounds only when a finite `maxLimit` is supplied.

### Public expression evaluation

Two functions evaluate a v2 value (a literal, an `{expr}` or a record of them) without running a rule:

- `evaluateToJson(value, env)` in `evaluate.ts` evaluates it in an `EvalEnv` and returns JSON (handles as tagged identities). It
  throws `EvaluationError`.
- `evaluateExpression(ctx, source, value, {trigger?, event?, lets?})` in `runtime/` builds the environment of `source` on the
  sheet `ctx` describes (the scope a step of that source sees, including `results` bound by earlier `let` steps passed as `lets`
  and `event` of the given `trigger`; default an `action` trigger without event) and returns `{ok: true, value}` or
  `{ok: false, diagnostic}`. It is synchronous and read-only: nothing is staged, committed or asked.

The sheet surfaces' `probe` in `surfaces.ts` (costs, previews, resource views, trait and amount bounds) is a thin wrapper that returns the value or
`undefined`; it does not run a rule on a staged copy. So a row with no quantity left (an inventory item at 0) does not make a probe
fail with "None left"; the run itself refuses.

## Runtime and host

### Runtime

The runtime lives in `web/src/automation/`. It has no wire or `RemoteCompatibility` change.
The sheet view and roll dialog call it through [Sheet UI surfaces](#sheet-ui-surfaces); no Online Play
host or DM Link path does.

- `evaluate.ts` interprets parsed expressions over typed runtime values (numbers, strings, booleans,
  arrays, records, `absent` optionals and opaque actor/resource/effect/entity/roll handles). Handles
  compare by identity only. Type mismatches, missing references, division by zero, nonfinite results,
  invalid `clamp` ranges and collections over the shared item cap fail with an `EvaluationError`; no
  value is coerced or defaulted.
- `runtime/` runs one rule as a staged transaction: `runRule(ctx, source, ruleId, event?)` copies
  `ctx.state` (`actors`, `fear`, the acting character's `automationState.sources` and inventory
  `quantities`), checks the event data and condition, executes steps in order, and returns
  `completed {state, operations, reports, results, segments?, inviteMaxClaims?}`, `skipped {reason}` (false condition),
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
  handle while they wait: `state()` is a copy of the run's staged state, and `join(state,
  operations)` makes completed runs started from it (the options selected in the requested roll's
  dialog) part of the run, replacing its staged state and appending their operations. Joining after the
  interaction answered, or without the acting actor, throws; `pending()` tells whether joins are still
  accepted, and `operations()` returns the run's operation log so far, so the sheet can commit the
  run's staged prefix once the roll was sent (see "Commit prefix" under Sheet UI surfaces).
  `RuntimeContext.party` tells whether each party member's player is connected. `selectTargets` offers
  only actors with a snapshot in `state.actors`; party members known by identity alone are not offered,
  because the browser has no host-linked data to act on them.
- Bounds: each executed step—including template, branch and iteration bodies—charges the
  `MAX_EXPANDED_STEPS` budget; nested scopes are limited to `MAX_WORKFLOW_DEPTH`; `forEach` rejects
  collections longer than `maxIterations` (itself at most the runtime item cap) instead of
  truncating; rolls accept at most `MAX_DICE` dice of at most `MAX_SIDES` sides; expression-valued
  interaction bounds may not exceed `maxLimit`; staged state obeys the per-source and per-sheet
  limits of [Persisted automation state](#persisted-automation-state).
- Diagnostics are `{path, code, message, source?, calls?}`. `path` is a JSON Pointer into the source
  automation, or into `/templates/<id>` for template steps, with `calls` listing the template chain.
  Codes include `reference`, `type`, `value`, `range`, `limit`, `unpayable`, `exhausted`,
  `interaction`, `handler`, `unsupported` and `source`.

`dispatch.ts` is the minimum sheet dispatch: `sheetSources` enumerates v2 sources in sheet order
after `syncAutomationState`, validating each block. Rows without an instance ID, invalid blocks and an
unreadable or newer saved state are reported as problems, never skipped silently; v1 sources are
ignored. `sheetContext`, `sheetActions` and `runSheetRule` build a runtime
context from the sheet and run a rule without modifying it; Fear and other actors must be supplied by
the caller.

Passive operations fold into the browser's derived values: the engine's `statTotal`/`statSources` iterate the active sources
(equipped armor and weapons, features including companion and effect features, heritage, loadout and borrowed cards,
inventory with quantity, and active effects) and add each v2 source's passive `modify` steps and
source-lifetime `grant` steps. `grant` of `hp`/`stress` folds into the HP/Stress slot capacity
(the tracked `hpSlots`/`stressSlots` delta, reversed on removal), `grant` of `armor` into the
Armor Score, and stat grants like `modify`. This covers traits, Evasion, thresholds, Proficiency,
Armor Score, loadout capacity, breakdown rows, `actor.stats` in workflows and every consumer of these
totals. `collectPassiveStats` evaluates synchronously and only the requested stat's steps (plus
`let`/`branch`/`forEach`/`call`), with `actor.stats` read lazily one value at a time, so a modifier may
read another derived stat. Values must be whole numbers; fractions need explicit `floor`/`ceil`. A source whose value depends
on its own stat's total (directly or through other stats and sources), whose evaluation fails, whose value is
not a whole number, or which cannot run (no instance ID, invalid automation or saved state, or a
replacement weapon carried on an effect, which has no source instance) contributes nothing to that stat
and appears as a problem row in its breakdown. Cycle results do not depend on evaluation order.
`withDerivedValues` memoizes the fold for one read-only computation (each outermost derived-value call,
and the sheet view's page build); it ends with that computation, so changes are never served stale.
Passive `grant` of `hope` is not folded: there is no Hope-maximum modifier.

**Passive roll modifiers.** A *passive roll modifier* is a before-roll rule with `activation: "automatic"`
whose steps are all `rollModifier` and which has no `label`, `description`, `texts` or `presentation`
(`isPassiveRollModifier`). The engine's `rollBonus` folds them (`passiveRollModifierValues`, which shares the passive stat fold
session and `withDerivedValues` scope), so roll defaults, the dialog heading, "Applied:" line, preview, sent expression and
breakdown include them, including conditional and effect-gated rules, with the sheet's source labels (a weapon is
"Name - Feature"), chat sources, order (active effects, then gear, features, heritage, cards, items) and whole-number rule.
Trigger `on`, `scope` and conditions are evaluated against the roll's `event.roll` and weapon (`sheetRollEvent`). A rule that
cannot be evaluated, or whose value is not a whole number, contributes nothing and is listed in `RollBonus.problems`, which the
roll dialog shows. Such rules are not listed as roll option rows. Rules with presentation, optional or required activation, or
other steps stay option rows. Triggers match the roll kind, not every roll tag: the extra `action` tag that reaction buttons
seed their first bonus with does not select `action`-scoped rules. The sheet UI surfaces are described in
[Sheet UI surfaces](#sheet-ui-surfaces); the `buildBatch`/`commitBatch` helpers of
[Host batch transactions](#host-batch-transactions) provide the host commit boundary.

### Host batch transactions

`buildBatch` and `commitBatch` in `web/src/daggerheart/automation/batch.ts` turn one completed staged result
into one `POST /api/automation/batch` request. A batch without operations makes no request unless it carries a `roll`, a `claim` or a report with an invitation, which the host must record. The browser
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

**One batch per sheet commit request.** `buildRequestBatch` turns a whole `CommitRequest` (several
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
changes). The host authorizes each run's [posted-roll changes](#posted-roll-changes) by that run's own source and
rule, so the automatic triggers of one roll, which share its roll reference, change the roll in one batch: the roll is
checked once and their changes apply in order. A request whose runs change different rolls in chat is refused before
sending. The requested roll's own run commits its rest before that roll's automatic triggers run (`RollGate.settled`),
so the triggers' batch starts from the committed sheet. Shared-pool operations (`{resource: {actor, pool}}`, see
[Shared and cross-source pools](#shared-and-cross-source-pools)) need no source snapshot: the host checks their `before`
values, so the prefix and remainder batches of a requested roll carry the pool values staged at each point, and manual
adjustment of a pool resource sets the pool. Each run of a multi-run batch is the running source of its own operations'
pool and state writes (`poolWrite` and `stateWrite`, see [Shared and cross-source pools](#shared-and-cross-source-pools)),
so each source writes only its own state and the pools it shares or write-binds.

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
not known whether it applied, never "nothing was applied". The ID is optional on the wire and part of the
version-1 batch.

The optional `reports` list (at most 20, each a non-blank title of at most 240 characters, at most 100 lines
of at most 1000 characters, and an optional roll source `{name, text, source}`) replaces the host's default
message: the host posts one "ACTION USED" message per report, in order, for the acting character, and the
first carries the batch's `automationRolls`. An empty list posts no message (only a death-move result or the
host's lines about a roll in chat that the batch changed still get the default one, titled by `label`), which is
how roll-option payments, table options, resource adjustments and runs without a report commit silently. A
declared nested source (a spell, a borrowed card, an effect feature) must carry the name
of the sheet row it reaches; a spell the stored card does not hold yet (a legacy unlinked card) is accepted by the
name its key carries only directly under a domain card row (`<card>/spell:<name>`, not under a borrowed card) and only
when the catalog indexes that card's spell, exactly as the host reads such spells from the catalog. Writes to a declared source rely on that
check. Without `reports` the host posts its default
single message. The sheet sends its own report lines (the same text it would log), so with `hostCommit` it
does not log them a second time (`SheetViewOptions.commitPostsReports`). `operations` preserves runtime
order; supported entries are `spend`, `change`, `changeFear`, `startCountdown`, `borrowCard` (see
[Card borrowing](#card-borrowing)) and recorded permanent `grant` (see
[Special card actions and permanent effects](#special-card-actions-and-permanent-effects)), `use` (plus its `per` reset period),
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
exception: the host evaluates their declarations itself (see [Shared and cross-source pools](#shared-and-cross-source-pools)).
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
`OnlineProtocol.VERSION` is unchanged. The optional `reports` and `requestId` fields are part of the same
version-1 batch, so they need no version change either. `RemoteCompatibility.VERSION` is unchanged because DM
Link contracts are unaffected. Since the staged runtime has no saved sheet revisions or HP healing floor,
the host checks the values available in the batch against current sheets and independently enforces
the locked-HP floor; unsaved client-side sheet edits can therefore produce a stale conflict.

### Host evaluation subset

The Online Play host evaluates expressions in Java (`dmmt.online.automation.HostEvaluator`) for rule
conditions, passive `modify`/`grant` values, spend amounts and interaction bounds. It never recalculates rolls (see
the transaction boundary in `AUTOMATION_V2.md`), so it supports a subset of the language:

- All literals and operators (`!`, unary `-`/`+`, `&&`, `||`, `==`, `!=`, `+`, `-`, `*`, `/`, `%`, `<`, `<=`, `>`,
  `>=`, `?:`) and the functions `min`, `max`, `floor`, `ceil`, `abs`, `clamp`, `lower`, `count`, `contains`, `sum`,
  `anyOf`, `allOf`, `minOf`, `maxOf`, `highest`, `first`, `at`, `present`, `coalesce` and the sheet queries `hasFeature`,
  `hasSheetFeature`, `hasEffect`, `hasCard`, `inLoadout`, `equipped`, `weaponDie`, `loadoutCount`, `cardCount`, `hasPool`
  (`PassiveStatFold.poolKeys`), `hasEffectTag`, `weaponName` and `weaponRange` (`SheetQueries`), `companionAvailable` and
  `companionTraining`. `ancestries` and `ancestryFeatures` are outside the subset (`unsupported`): only the sheet's choices
  read them.
- The roots `actor` (field reads only), `source`, `gm`, `character`, `params`, `resources`, `state`, `modes`,
  `results` and `locals`. Values are numbers, booleans, strings, arrays, records and optionals; the caller supplies
  every root except `actor`, whose read model (`HostActor`) takes the derived `stats` from the caller.
- `actor.tracks` includes the core pools `scars` and `permanentHp` and the companion's `companionStress`. `PassiveStatFold`'s
  `resources` root includes a source's pool bindings and shared resources, read from the sheet's `resources` map as in the
  browser; other host callers supply `resources` themselves (see
  [Shared and cross-source pools](#shared-and-cross-source-pools)).
- `track` and `resource` return resource handles (field `id`, compared by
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

**Host stat totals.** `CharacterSheetRules` computes the host's trait totals (including Spellcast), Proficiency and
loadout capacity as the sheet's base value plus the v2 passive `modify`/`grant` operations folded by
`dmmt.online.automation.PassiveStatFold`. The fold mirrors the browser's passive fold (see [Runtime](#runtime)): the browser's
active-source walk (`namedSources`, with companion training, effect features and the borrowed card of disabled actors excluded),
its source instances, validation and saved-state checks (`sheetSources`), the synchronous passive step runner
(`collectPassiveStats`), the whole-number rule and the order-independent cycle handling of `passiveFoldSession`, with the same
problem messages. `actor.stats` reads these totals lazily. Evasion, Armor Score and the damage thresholds come from
`dmmt.online.BrowserStatRules`, a port of the browser's `derivedStat` and its rules (`namedSources`, `modifierActive`,
`modifierValue`, `evalValue`, `unarmoredBase`), so v2 modifiers can read them; `host-stat-parity.json` pins them (`derived`) for
every case. A source that cannot be evaluated contributes nothing to totals other modifiers read, as in the browser, but a total
the server requests (or the save check's capacity, when it is exceeded) fails with the source's problem instead of returning a
partial value. The host's totals equal the browser's: Proficiency is `derivedStat(c, 'proficiency')` (at least 1), except the
unfloored Proficiency (`unflooredProficiency`, at least 0; Deathrun's `deathrunProficiency`, which `outgoingDamage
minimumProficiency: 0` reads), and a trait's modifiers count even without a row of that name.

### Host automation accessor

`dmmt.online.automation.SourceAutomation` is the one accessor through which Online Play host code reads a source's
automation.

**Which copy.** Host code identifies a source in one of two ways, and each has its own copy rule:

| Read | Source identified by | Copy read | Accessor |
|---|---|---|---|
| Sheet scope: stat totals, save checks (`CharacterSheetRules`, `PassiveStatFold`) | the row, effect instance or borrowed card the sheet walk visits | the stored copy, which hydration refreshes from the catalog (`CatalogSheets` and `preferCatalogCopies`: the catalog copy replaces any differing stored copy of an indexed source when either is v2) | `SourceAutomation.of(row.automation)`; an effect instance passes the effect object, whose `EffectDef` fields sit on it |
| Action scope: actions, roll triggers, uses, reloading (`SheetStore.catalogAutomation`) | the legacy usage key (`feat:`, `card:`, `weapon:`, `armor:`, `item:<name>`, `card:<card>/<spell>`) and the source's name | the catalog copy when the catalog indexes that name, else the stored copy (Copycat's borrowed card and effects always use the stored copy) | `SourceAutomation.resolve(catalogCopy, storedCopy)` |

The catalog index keeps v2 blocks, so a source's v2 copy in the catalog wins over a stale copy on the
sheet. Pass `catalogAutomation(key, name, null)` as `catalogCopy`: with a `null` fallback it returns null exactly
when the stored copy is used (no compendium folder, a Copycat key, or a name the catalog does not index), and `resolve`
then reads the stored copy. A category catalog file (one `refresh` reads) that cannot be read fails the request
with a visible error instead of falling back, since it may hold a newer (v2) copy; other unreadable `*.json` files fall
back to the stored copy. Death moves read, with a compendium folder, only the catalog copy by name.
A v2 weapon source that cannot run contributes no reload check, profiles or damage pools, as `collectPassive` drops it. Passing
the stored copy as the fallback instead would
give the same automation but report `origin() == CATALOG` for what is really the stored copy. The accessor never falls back from
a v2 copy to a v1 copy and never converts: v2 state is keyed by the source
instance key (see [Persisted automation state](#persisted-automation-state)), which the caller derives.

**Action-scope reads.** `SheetStore.sourceAutomation(key, name, stored)` is the action-scope accessor. The host reads
no v1 automation. A source still in v1 form fails visibly:
`requireCurrent(name)` throws `IllegalArgumentException` with `legacyProblem(name)` (a rejected request or batch), the stat fold
reports it as a problem of every stat (`PassiveStatFold.contributions`), and `HostCatalog` logs the v1 sources of each catalog
file at load. Fields the host itself acts on are read in their v2 form through `HostWeaponRules` and
`PassiveStatFold.passiveOperations` (`collectPassive`'s passive operations of the sheet's runnable sources): `reloading`,
weapon profiles (`weaponProfile`, also in `RollIdentity`), the weapon and effect damage pools (`damageRules`, as
`passiveDamagePools` adds them) and a weapon's `damageDie` options (`outgoingDamage`). The half-Proficiency weapon-damage request
names its selected v2 options in `weaponDamage.v2Options` (`[{source, rule}]`), whose `outgoingDamage` settings the host adds.

**The view.** `version()` is `V1` (an automation object without `rules`, including `{}`), `V2` (an object with
`rules`) or `NONE` (absent, null or any other non-object value), and `origin()` says whether the stored or the
catalog copy was read. `NONE` is host-only: TypeScript's `isAutomation` is false for every non-object, so host code
must not read `NONE` as "TypeScript says v1". A `NONE` source has no automation
to read; catalog validation rejects a non-object `automation`.

- There is no v1 view. `isLegacy()` is true for a `V1` source with at least one field (`{}` carries nothing),
  `requireCurrent(name)` throws for it, and `legacyProblem(name)` is the message ("Rewrite its automation as automation v2
  (edit its catalog entry, or remove and re-add it on the sheet)").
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

`PassiveStatFold` validates and reads v2 rules and declarations through the view; the host totals
(`BrowserStatRules`) read no v1 `modifiers`.

**Worked example: reading `reloading`.** A weapon's reload check is a passive rule step
`{type: "reloading", dice: {count: 1, sides: 6}, fail: 1}` (`fail` is an integer literal; the dice counts
may be expressions). A read of it through the accessor:

```java
// The action-scope copy rule, then one v2 read.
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
which compiles it against the real API and tests it. A v1 source fails visibly (`requireCurrent`). It calls
`v2("weapons", weaponName)`, so an invalid v2 source fails naming the weapon. It then takes the first `reloading`
step of a passive rule that `applies(rule, env)`, and evaluates the dice counts with `evaluate(value, env)`. A whole
number is required. An `EvaluationException` from a condition or a value becomes an `IllegalArgumentException`
naming the weapon and the pointer (`/rules/0/condition`, `/rules/0/steps/0/dice/sides`), which the request's caller
reports as the request's error, as it does for "is unloaded". `actorId`, `stats` (a `HostActor.Stats` for `actor.stats`) and
`campaign` stand for the caller's rolling actor, its stat totals and the session's campaign.

The host does not call the example: its own reload check (`DiceService.applyReloading`) reads the step through
`SheetStore.sourceAutomation` and `HostWeaponRules.reloading`.

## Presentation and texts

### Machine markers and display texts

Code never matches on a text a player sees. Where it has to recognise a message, roll part or rule, it reads a marker or a
structured field, and the shown text is display only (so `texts.json` and entry texts can change it freely):

- **Chat report markers** (protocol, not texts): the first line of a report message, `ACTION USED`, `SHORT REST`, `LONG REST`,
  `DAMAGE TAKEN` (`ACTION_REPORT_MARKER`, `REST_REPORT_MARKERS`, `DAMAGE_REPORT_MARKER`; host `ChatReportMarkers`). The browser
  never shows that line; it renders its own banner. Changing a marker breaks older peers.
- **Death-move reports**: the host sets `deathMoveReport: true` on an action report message that records a death move (the
  browser shows the "Death move" banner). Messages of older hosts and stored history are recognised by their title prefix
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
  Bone/Valor read the flag, and only stored rolls posted without it are recognised by the labels Smite, Invoke Torment and First
  Strike. Which rolls double is decided by the rule's data
  ([Required step texts, doubling and combo labels](#required-step-texts-doubling-and-combo-labels)).
- **Dice resource note**: the breakdown note label `Dice resource` (`DICE_RESOURCE_NOTE`, host `WarriorAutomation`) is a
  protocol tag, not a text.
- **Manual override**: identified by its `source` (`manual:armor-slots`); its effect key `Manual override` is a stored machine key
  (`MANUAL_OVERRIDE_KEY`), its name is display text.
- `{source}` in a step's `unavailable` text is filled only through `formatText` (as every other template).

**Classification without display data.** A passive roll modifier (`isPassiveRollModifier`: automatic before-roll rule without
`presentation`, all steps `rollModifier`) and a roll reward bonus (`isRollRewardRule`, both validators: automatic after-roll rule
for the roller, no claims or `presentation`, all steps `rollReward`) are derived from the trigger, steps and
`presentation` only. `label`, `description` and `texts` never change the classification, so required texts can be added to these
rules without changing what they do.

### Required texts

Every text a player sees of a rule is explicit data in the entry, so a search for it finds the file that holds it: no reader
has a default for a missing one (no `rule.label ?? source.name`, generated `<origin> - <source> - <label>` title or applied
label), and both validators reject a rule without one (code `texts`, path `/label` or `/texts/<field>`, message
`This rule requires texts.<field>: every player-visible text is set explicitly` or `This rule requires a label: ...`; checked
after the rule's other checks; `requiredRuleTexts` in validate/, `AutomationValidator.requiredRuleTexts`; blank counts as
missing). By what the app shows of the rule:

| Rule | Required |
|---|---|
| passive rule, roll reward bonus (`isRollRewardRule`) | nothing |
| passive roll modifier (`isPassiveRollModifier`) | `texts.applied` (its roll breakdown line; no label) |
| every other rule (it runs: run notices, commit label, `{label}`) | `label` |
| action, action timing | `button` unless chat-only or `presentation.hidden`; `chatButton` when the chat offers it (`visibility` `chat`/`both`, `offer: "allyDamage"`); `reportTitle` unless `noReport` |
| action, `downtime`/`rest` timing (a rest choice) | `button` |
| action or roll rule that requests, posts or reposts a roll (`requestRoll`, `requestChatRoll`, `requestDamage`, `repostRoll`, `dualityDice repeat`, nested steps included) | `roll` |
| before-roll rule | `name`, `option` (its row and run label); `applied` when it adds a `rollModifier` or `outgoingDamage`; `doubled` when its `outgoingDamage` has `multiplier: 2`, `combo` when it has `combo: true` ([Required step texts, doubling and combo labels](#required-step-texts-doubling-and-combo-labels)) |
| after-roll rule | `chatButton`; `reportTitle` unless `noReport` |
| claim | `chatButton`, `reportTitle` |
| `damage.before` (a mitigation option) | `name`, `option` |
| rest event (`rest.started`/`move`/`completed`/`ended`, a rest choice) | `button` |
| `rest.reported` | `reportTitle` |
| watch | `reportTitle` |

Other fields stay optional: `blocked` (a prefix of the blocker), `optionNote`, `report` (the generated lines are shared
phrasing). The entry-level `automation.texts.reportTitle` is not read: each reporting rule carries its own. An option row's value
and dice are appended after `texts.option` unless the text is the entry's own wording (any text other than the rule's label
repeated, or `{label}`), which may already name them.

**Standard wording.** `required-texts.ts` (`fillAutomationTexts`, host `RuleTexts`) writes a missing required text with the app's
standard wording, as literal text (braces doubled), named as the sheet shows the source: `label` the source name (a
`damage.after` rule: its ID, the only place it shows); `button`, `chatButton`, `roll`, `option` the label (`button` of a
highest-trait attack: `Attack {traitValue} ({trait})`, filled when shown); `name` the source name; `reportTitle` and `applied`
`<origin> - <source> - <label>` without repeats (`sourceActionLabel`; a claim's report title is its label; a passive roll
modifier's breakdown line the source name, a weapon's `<weapon> - <feature>`). The origin is the class name for a class's
features, the subclass name (without its class) for a subclass card's, the entry name for heritage and transformation features;
nested sources (an effect's own automation, its features, a companion option) have none. An effect with `bindings` repeats its
bound name and labels as `{source}` and `{label}`. The host batch requires `label`.

### Required step texts, doubling and combo labels

**Rule texts.** Two more `texts` fields (`TEXT_FIELDS` in texts.ts, `TextTemplates.FIELDS`, the JSON Schema's `texts`), each
required on a before-roll rule by what it does (`requiredRuleTexts`, same code `texts` and message as for
[required texts](#required-texts)):

| Field | Required when | Shown as |
|---|---|---|
| `texts.doubled` | the rule's `outgoingDamage` has `multiplier: 2` | the doubling entry of the doubled damage roll's breakdown (e.g. `"Smite"`) |
| `texts.combo` | the rule's `outgoingDamage` has `combo: true` | the Combo Dice entry of the damage roll's breakdown (e.g. `"Combo Strike rolls"`) |

**Doubling is decided by the data.** `outgoingDamage {multiplier: 2}` is a rule's explicit doubling flag; for example Smite (both
rules), Invoke Torment and First Strike set it, as their card texts double the damage. Sigil of Retribution adds d8s and has no
multiplier, so it never doubles. The browser doubles the roll for the selected flagged options (`damageRollFormula`) and marks
every contribution of the request `doublingOption: {label, options}` (the first option's `texts.doubled` and the applied labels
of the doubling options, `RollContribution.doublingOption`; named apart from the posted entry's own `doubling: true`); the host
resolves the doubled roll from that marker and labels its doubling entry with `label` (`RollResolver.resolve`; an invalid marker
is refused "Invalid roll contribution"). The host does not match labels on requests. The posted doubling entry keeps
`doubling: true`; stored rolls posted without that flag are recognized by the labels Smite / Invoke Torment / First Strike
(`PostedRollEdits.LEGACY_DOUBLING_LABELS`, stored chat history only).

**Combo and matching dice are found by markers.** A combo or matching-dice option always sends exactly one marked contribution of
its own: its first roll modifier whatever its value, or a zero one when it adds none. A combo's carries `combo: <texts.combo>`,
a matching-dice option's `matchingDice: true` (`RollContribution`). The host rolls the Combo Dice under the `combo` label (in place
of a plain zero contribution, beside one with its own value) and adds the matching-dice bonus to the marked contribution under its
own label (`OnlineSessionServer.anchorIndex`). A damage roll with `damageRules.comboDie` or `matchingDice` but no marked
contribution is refused ("Invalid Combo Die." / "Invalid roll contribution"); the host searches no labels and adds no fallback
entry. The posted Combo Dice entry is marked `comboDice: true` (`PostedRollEdits.COMBO_ENTRY`, `RollDetail.comboDice`) and every
roll the host posts with a breakdown carries `markedEntries: true`, so posted-roll edits, `repostRoll` and the browser's dice
pools read only the marker; only a roll without `markedEntries` (stored chat history) is read by the label prefix "Combo Strike"
(`LEGACY_COMBO_LABEL_PREFIX`).

**Step texts.** A step's player-visible texts are required too (`requiredStepTexts` in validate/,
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

The readers have no fallback (`stepText` in required-texts.ts throws for a missing one): the shared phrases
`blocked.notEnoughAvailable`, `blocked.noDiceToRemove`, `blocked.notEnoughDice` and `blocked.entityLimit`, the source name of
a damage pool and the pool ID of a binding are only the defaults the text filler writes. A transform or summon prompt is the
calling rule's required `label` (`promptLabel`, no fallback).

**Standard wording.** `fillAutomationTexts` also fills these (`defaultRuleText`, `defaultStepText`): `doubled` the source's name,
`combo` "Combo Strike rolls", each `unavailable` the shared phrase above (a `repostRoll`'s with the source's name as a literal), a
`damageRules` `label` the source's name, a `bindPool` `label` its pool ID. The `damage.after` rules of Blood-Touched and
Valor-Touched (`damage-reward-1`) are labelled with their rule ID: the label shows only in the "<source>: <label> was not applied
(...)" line of a rule that cannot be applied, which these valid rules never produce.

### Entry-specific texts

Entry-specific prose lives in the catalog entries, not in browser or host code.

#### Death-move texts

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
when the character has an alternative recovery. A stored roll without `undyingTexts` keeps the wording it was posted with (stored
chat history only, `undyingTexts` in death.ts). A Life Ward that carries no texts of its own is worded by its card's catalog
declaration. The Life Ward / Spectral Form report keeps one title, `death.reportTitle` with the shared `death.stateLabel`; a bonus
request without its source is refused with the shared `death.refuse.bonusUnavailable`.

#### Companion texts

A `companion` declaration requires `texts {weaponFeature, weaponText, command}` (`COMPANION_TEXTS`, same code and message): the
feature of the companion's attack row and the command text a companion roll's source shows. The row's name is the shared
`companion.weaponName` (`{companion}: {attack}`). The Armored refusal and intercept line name the declaration's armored option.
A `companionIntercept` step requires `confirm` (same code and message): what the damage dialog asks before the companion takes
the hit. The companion's generic lines (marked Stress, unavailable, returns, the last-HP rescue, the downtime clear, the Armored
lines) are shared `companion.*` keys.

#### Party grants

`Effect.partyGrant {effect, dismiss}`: while the holder carries the effect, the host gives every party character (the holder
included) one copy of `effect` per holder (`PartyGrants.java`), which its owner cannot remove; the effects list shows `dismiss` as
the reason. A missing copy is given again; copies end with the granting effect. Copies are host instance data: `partyGrantFrom`
(`<holder id>:<grant key>`), `partyGrantDismiss`, `sourceActorId`, and `source` (the granting effect's source). The granted effect
cannot grant another, has no bindings and no expression (`A granted effect cannot grant another`, `The host gives a granted effect
without evaluating bindings` / `... an expression`, code `context`). For example the Elemental Aura: Earth effect declares its
party-wide Earth bonus this way; the host finds no effect by name. A copy in the older host-built form (`earthAuraGrant`) is
replaced on the first synchronization at which its druid's aura carries `partyGrant`; until then it is kept as it is (still
unremovable, logged once), so a missing catalog never takes a grant away.

#### Shared phrasing

Generic wording that is the same for every entry is in `texts.json`: the Unloaded effect and Reloading check
(`effect.unloaded.*`, `blocked.unloaded`, `roll.reloading.*`, `{weapon}`), Forager's lines (`rest.forage.*`, named by the foraging
card as `{source}`), the doubling and damage-rule note impacts (`damage.note.*`), the combo dice limit
(`roll.blocked.comboDiceLimit`), the weapon-rule note impacts and their generic label (`damage.note.onesAs`, `.explodeOnce`,
`.explodeRepeat`, `.onesBonus`, `.weaponFeature`), the maximized-die note (labelled by the option's `texts.name`), the host's
sheet-save refusals (`sheet.blocked.*`, the locked-HP one named by its effect) and the forage refusals (`rest.blocked.forage*`;
a foraged consumable is counted by its flag or catalog id, not by a name prefix). The maximum-ones and reroll-below notes are
labelled by the sources the browser names in the request (`damageRules.maximumOnesLabel`: the damage rules label;
`damageRules.rerollBelowLabel`: the option's shown name); without a label the host adds no note.

### Sheet UI surfaces

The shared sheet surfaces are data-driven: they do not branch on feature, card or rule names.
`surfaces.ts` builds source/action/resource/counter read models and before/after roll views;
`widgets.ts` renders the rows, option controls, reports, inline status and themed choice/amount dialogs.
`view.ts` delegates v2 sources to `automationSourceRow`, adds v2 options to the roll dialog and displays v2
resources in the header (adjustable by hand once a commit callback exists, see below). `ResourceView.group` is respected and
`cardOnly` resources are omitted from the header. Header placement (`headerResources`): resources of active class, subclass,
heritage, equipment and effect sources show there; those of a domain card (loadout or borrowed card, or a spell) or an inventory
item or consumable, any resource sharing such a source's pool, and a binding of another character's pool
(`bindPool {actor: "source"}`) show only on their own card or effect row. Read-only sheets disable v2 controls.

**Interactions and display hints.** `choose`, `selectTargets`, `selectEntities`, ordinary `requestAmount`
and `requestRoll` use themed dialogs; cancellation cancels the workflow. A before-roll rule can start
with inline `requestAmount` and `choose` controls. A bounded amount supports a literal `default`,
optional `initialFrom: "attackFear"`, `unavailable`, `costSuffix`, `bonusSuffix` and, for the ordinary dialog, `submit` (the
label of its confirming button, default "Continue"); the attack Fear face is used only when it is a whole number in range. An
inline choice has unconditional explicit options, exactly one selection, an optional literal/expression default, optional
numeric option details and an optional accessible label. Controls appear beside the checkbox and bind before preview/staging,
without another dialog. Other inline placements are rejected. Honors include
`presentation.hidden` (including hidden automatic rules), `presentation.confirm`, `presentation.noReport` (true on an action or an
after-roll rule: no "ACTION USED" report is logged when it completes, for example for a resource-roll dialog and for the chat
rolls and damage its host or chat card made for a trigger), `presentation.explicitReport` (true on an action or an after-roll
rule: its report lists the leading cost line and its own `report` step lines only, not the lines generated for its other state
changes), `presentation.chatButton` (`primary`, `secondary` or `tertiary`: the style of the rule's chat card button, which wins over
every default; see below), `presentation.sheetButton` and `presentation.menu` (a sheet action's button style and button menu; see
[Sheet UI surfaces](#sheet-ui-surfaces)), `presentation.cardOnly`, `presentation.hideProseControls`, `presentation.resourceLayout: "card"` (resources stay in the
header and on the compact source card but leave the action row), `presentation.effectCounters` (read-only
"value / dMax" or "Inactive" of the first active effect with that name, from its number state `counter` and the state
step's derived, never-saved `max`), `presentation.dicePools` ([dice pools](#dice-pools): the held die effects of a
key with their saved face and their own action rules as controls, in the header and on the quick-access card), trigger
visibility/timing/default activation, and the documented `texts` fields. Before-roll `presentation.selectionGroup`
blocks mutually exclusive selections across rows. Before-roll `presentation.optionValue` optionally specifies the numeric row
preview independently of the mechanically evaluated modifier (alternative bonus sources do not change the ordinary per-unit row
text); `presentation.optionDice` similarly preserves the unselected dice preview. `mergeRollModifier` keeps a rule's modifier
terms in their original aggregate expression, while rules without it retain their separate terms. `optionId` and
`optionOwnUses` retain selected source/option tags, including independent-use keys. Action amount selection precedes
`presentation.confirm`; cancelling either stage does not pay, report or commit. Availability is checked
before enabling controls and again at runtime. `keepItem` has no UI surface: an item that is not used up has no `consumeItem`
step. With a commit callback, v2 resources are set by hand: `resourceAdjustment` stages one `change {operation: set}` run,
clamped to 0, the resource maximum and, when the resource itself declares a `groupMax`, that limit minus every other member of
its group, computed by the runtime's own capacity rule (`resourceCapacity`: a shared pool's group is the character's pools and
resources of that group, each key once; a local resource's is its own source's local resources; the input's `max` shows that
room, `ResourceView.room`), and commits it with no report; without a callback, and on read-only sheets, the inputs stay
read-only. Rest choices and downtime actions run in the rest dialog, not from the sheet's rows
([Rest and downtime actions](#rest-and-downtime-actions)). `adjustDamage` and `damageGate` are read by the incoming-damage
dialog only ([Incoming damage and mitigation](#incoming-damage-and-mitigation)). Entity display and entity-change
reports are described in [Entities](#entities).

**Counters.** The source row shows the uses left of every declared counter ("1/1 per rest", texts.json `counter.text`):
grouped with the sheet actions that spend it when only some of them do, else at the row end, so a counter that every sheet
action, no sheet action or only a roll option, chat trigger or damage option spends is always visible on the card
(`sourceView`, `SourceView.layout`).

**Modes.** The source row shows each mode group with an active mode as a read-only field: the group ID as its
label (`elemental_form` reads "Elemental form") and the name of the effect the group's `setMode` step applies for that
mode (else the mode ID); a group without an active mode shows nothing (`SourceView.modes`, `modeField`). An action
report names a mode change instead of the effect it applied or removed for it: `entered <mode effect name>` for a
`setMode`, `left <mode effect name>` for the previous mode's effect that `setMode` or `clearMode` ended (named by the
source's `setMode` definitions when an earlier run applied it). Item use (`consumeItem`) adds no report line.

**Commit boundary and folded operations.** `SheetViewOptions.onCommit` receives the actual
`CommitRequest { actor, sources, label, runs[] }`. Each run carries `source`, `rule`, `label`,
optional `event`/`phase`, `before`, completed `result`, `folded` operations, and a report. A selected
roll-option stage runs rules in order on chained state and sends all runs in one callback; each run's
state-changing operations remain in `result`, while classified roll-pipeline operations are in
`folded`. Before-roll modifier expressions read the panel's original pre-payment snapshot via
`RuntimeContext.rollSnapshot`; costs and other ordered steps continue to read chained staged state.
The default callback only shows a notice, returns `false` and applies nothing. On Online Play the sheet uses
`hostCommit`: every request becomes one atomic host batch ([Host batch transactions](#host-batch-transactions)), so several
runs commit all or nothing. A request's optional `reports` are its chat records (the "ACTION USED" cards the sheet would log);
an adapter that posts them with the commit sets `commitReports`, and the sheet then logs a report only for a run applied
without the callback. Roll-option stages, table options and resource adjustments carry no report.
`SheetViewOptions.partyMembers` supplies the party to `sheetContext` (`party`) for `selectTargets`.

Before a roll, `rollModifier` contributions and `rollDifficulty` plus supported `dualityDice` changes
are folded into the outgoing roll (difficulty and Duality changes apply to action/reaction rolls).
Passive `damageRules` feed the outgoing damage request. `rollOutcome` before a roll, `damageRules`
from a selected option, and `adjustDamage`/`damageGate` (validation keeps both in `damage.before` rules) are blocked; unsupported
roll operations are not silently applied. Staging is local (the selected options run on the sheet's state, asking only the
player), and nothing host-bound comes before the dice: the roll is sent first, with the staged roll changes folded in, and the
stage commits afterwards (`CommitRequest.rollSent`). A send that fails commits nothing, and the dialog stays open to retry (the
retry stages again, replaying the same dice). Inside a requested roll (and in the damage dialog of a `requestDamage` step) the
options are previewed and staged from the requesting run's staged state and join it through `NestedRuns` instead of committing
separately; joining is local, so it happens right after the send, before the dialog closes. Options that roll a table commit the
steps before the table with the stage, and the table onward runs after the send (see `spend` above). The automatic after-roll
triggers of a roll the sheet sent wait until the commits sent with it (its options' stage, the requesting run) have settled, so
their batch starts from the committed sheet and neither batch is stale; that wait happens after the roll is already in chat.

**Commit prefix (requested rolls).** A run cannot finish before its requested Duality roll is posted,
since it continues with the result. The roll owner sends the roll at once and, once the dialog's options joined, calls
`RollGate.posted` on the `NestedRuns` handle: the sheet then commits the run's staged prefix (its operations so far, the
joined options included, folded roll operations left out) as one batch with no report, from the run's starting state,
in the background while the run goes on with the roll's result. When the run completes, the rest of its operations
commit as a second batch after the prefix and from the prefix's staged state, with the run's whole report (logged
locally when nothing is left to commit). A prefix the host rejects leaves the roll in chat; the player is told "The roll
was sent, but its automation costs could not be applied: <reason>", the sheet reloads the committed state, nothing is
retried automatically, and the rest of that run is not committed on its own. A lost answer keeps the request-ID flow: the
player may resend the same batch, never blocking the roll. A cancel, a failing later step or a rejected second batch
leaves the posted roll and its paid prefix. A run with several requested rolls commits one prefix per
roll, in order. A send that fails (not connected) commits nothing and cancels the run. A `requestDamage` run continues
once the damage roll was sent and the dialog's options joined, and commits as one batch after the send, since the run
never learns the damage result. A `requestChatRoll` is sent when its run completes, right before the run's commit, so a
run cancelled or failing before then posts no roll and pays nothing; a post that fails commits nothing. `requestRoll` runs
only in action rules (validation code `context`, checked again by the runtime for steps a template reaches): roll options
and after-roll triggers commit with or after another roll. The automatic after-roll triggers of these rolls wait until the
requesting run has committed (or ended).

A cost batch the host rejects (stale or invalid) after its roll was sent leaves an unpaid roll in chat; the player is told, and
the sheet shows the committed state. The roll owner shows a batch's committed roll operations (`automationRolls`) on its action
report as a compact roll strip (label, dice, total); clicking it opens the breakdown with each roll's dice and total.

After a roll, `rollModifier`, `rollOutcome`, the `dualityDice` `swap`, `bonus` and `reroll` operations and
`editDice` of the event roll stay in the commit run's `result` with the run's `roll`, for the host to apply
([Posted-roll changes](#posted-roll-changes)); a `dualityDice` `repeat` is folded and posted by the roll owner
before the run commits (nothing host-bound comes before a visible roll), and the run, with its per-roll claims,
commits right after it. A clicked trigger takes its claims on this sheet at once, so a second click or another rule of its
claim group posts nothing; the claims are released when nothing was posted or applied. A repeat that could not be sent
commits nothing, and a commit or claim the host rejects after the repeat was posted leaves the repeat in chat with "The roll
was sent, but its automation costs could not be applied: <reason>". The repeat's own automatic triggers wait for that commit.
`rollDifficulty`, `damageRules` and `adjustDamage` after a roll stay blocked. `editDice` of a roll made by the rule itself
remains an ordinary operation. A declined or failed after-roll run is not reported as applied.

**Requested rolls.** With a live `SheetBus`, a request opens the roll dialog for the requested trait,
attack/reaction mode and difficulty, with `texts.roll` as its title when present. The requested reaction
mode is locked, and the rule's roll source is attached to the outgoing request. Runtime requests carry
`origin {source, rule, action?}`; `requestRoll.action` carries the action ID. The sheet
resolves that source instance to its canonical feature/card tag, including nested spells, and adds
`featureAction:<card key>:<action>` for card actions. These mechanical identities survive posted-roll
reconstruction and `source:<exact tag>` trigger matching. Highest-trait buttons retain
`Attack +N (Trait)`; missing trait/Spellcast/Beastform availability disables the button with its
blocker and is still defended at execution. Requested rolls do not invent a generic "rolled N"
report line. `automation.presentation.spellcastDifficulty` supplies prose Spellcast difficulty before
sending, including nested spells; it is not a posted-roll edit. The workflow accepts
only the matching ref from this sheet; it cancels on dialog cancellation or disconnect and times out
after 30 seconds if no matching roll arrives (including a host-rejected roll). A failed/declined roll
does not commit the outer run. Snapshot replay does not deliver roll messages to `SheetBus`, so it
cannot satisfy a pending requested roll.

**After-roll controls and execution.** Every sheet a client controls paints its controls on a roll's chat card: optional
`self` and `any` rules on the sheet's own roll, `ally` and `any` rules on another character's roll
([Per-roll claims and audiences](#per-roll-claims-and-audiences)), in the section of their style; hidden optional
rules stay hidden. Automatic rules have no button, including hidden automatic rules: they run once per sent roll of the sheet,
sequentially on staged state, with one commit request for all eligible state changes. Duplicate delivery is ignored. A rule
whose per-roll claims the roll already holds is not shown. A repaint reuses the same control and status element for a given
roll/source/rule; a running claim cannot run twice.

**Chat button style (`presentation.chatButton`).** Every chat card button a rule offers has one of three styles: `primary`
(filled), `secondary` (plain) or `tertiary` (the muted related style). A rule's `presentation.chatButton` sets it and wins over
every other choice. On a roll card the style also picks the button's group: `primary` sits with the result (beside the Hope
reward and Damage buttons), `secondary` with the features and `tertiary` with the other buttons. Without it an after-roll
control is `secondary` when its trigger names a source (`on: "source:..."`) and `tertiary` otherwise, a chat follow-up
(`followUp`) is `primary`, and a claim, an ally-damage reaction (`offer: "allyDamage"`) and a `rest.reported` reroll are
`secondary`. Both validators reject the field (code `presentation`) on any other rule: a before-roll option, a passive, watch or
other event rule offers no chat button.

**Sheet button style (`presentation.sheetButton`).** A sheet action's button is `primary` (filled) unless its rule sets
`presentation.sheetButton` to `secondary` (plain) or `tertiary` (the muted related style).

**Button menus (`presentation.actionMenus`, `presentation.menu`).** A source's automation may declare
`presentation.actionMenus: [{id, label, style?}]`. A sheet action rule with `presentation.menu: "<id>"` is then an entry of that
menu instead of a button of its own: the row shows one button, the menu's `label` (a text template like `texts.button`, with the
rule variables of the menu's first shown action) and a menu marker, styled by the menu's `style` (`primary` without it). A click
opens a popup menu of the menu's shown actions in rule order, each with its own button text and cost; a blocked action stays in
the menu, disabled, with its blocker as the reason. The menu sits where its first shown action would; a uses counter any of its
actions spends groups the whole menu with that counter. A menu with one shown action is that action's plain button, and one
without shown actions (all hidden by their `condition`) is not shown. The menu button is disabled only when every action is
blocked for the same reason, with that reason as its tooltip. Use a menu for variants of one action (Mending Touch's four
heals behind "Mend") or for bookkeeping beside a main action (Sigil of Retribution's "Manage" menu, `style: "secondary"`).

Both validators reject (code `presentation`) `sheetButton` or `menu` on a rule that is not a sheet action (an action rule with
action timing that is not chat-only) and `sheetButton` on a rule in a menu; (code `reference`) a `menu` that names no declared
menu and a declared menu that no rule names; and (code `duplicate`) two menus with the same `id`.

**Roll events and reconstruction.** `sheetRollEvent` supplies the before-roll fields from the actual
dialog input: tag-derived kind, tags, selected weapon/name/effective range/ownership, magic, damage
source and active spell card/domain. After-roll fields are reconstructed from the host message. When its
`ref` matches a roll sent by this sheet, saved request details preserve the selected weapon (including
feature or inactive weapons), tags and roll source; otherwise message-based reconstruction remains the
fallback (weapon lookup is limited to active and companion weapons). Each dice term of a `RollDetail`
expression claims its own faces in order, with that term's sides and keep/drop rule (as the chat card
shows them); faces no term accounts for are omitted, and a plain roll without a breakdown is read as one entry of its
expression. `RollDetail` does not transmit kept/dropped status; the browser and the host both derive it from the
expression and the current faces, including after host-applied edits ([Posted-roll changes](#posted-roll-changes)).
Malformed rolls safely produce no triggers. The schema fields and their producer tests are in `roll-event.ts` and
`roll-event.test.ts`.

**Limits.** Party members known by identity only (no host-linked copy, see [Host-linked actors](#host-linked-actors)) are
offered only by `selectTargets from: "anyActor"`. Previews evaluate expressions through the public expression-evaluation API
([Public expression evaluation](#public-expression-evaluation)). Any further protocol change must assess
`RemoteCompatibility.VERSION`. The schema permits `activation: required` only on before-roll triggers, so after-roll rules have
no required activation.
