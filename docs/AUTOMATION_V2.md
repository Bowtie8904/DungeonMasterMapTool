# Daggerheart automation v2: concepts and design contract

[Concepts](#concepts) introduces the automation model: vocabulary, a worked example, the rule run flow and where a step type
is implemented. The [design contract](#status-and-purpose) records the principles every change must keep. Terms shared with
the rest of the application are in the [glossary](OVERVIEW.md#glossary).

## Concepts

### Vocabulary

The JSON shapes are defined by `src/main/resources/daggerheart/automation-v2.schema.json` and typed by
`web/src/automation/schema.ts`. A catalog entry nests them like this:

```text
catalog entry (dmmap-daggerheart/<category>/<id>.json)
└─ automation                      a source's automation block: {rules, notes?, texts?, presentation?}
   └─ rules[]                      Rule: {id, trigger, condition?, label?, texts?, presentation?, steps}
      ├─ trigger                   when the rule runs
      ├─ condition                 boolean or expression; false skips the run
      └─ steps[]                   ordered steps; some nest more steps
         ├─ branch.then/else, forEach.steps, table outcomes[].steps
         └─ applyEffect.effect
            └─ automation          the effect's own rules: a nested source while the effect is held
```

- **Source.** Anything that carries an automation block: a catalog entry, one of its `features[]` or `spells[]`, and at run
  time the sheet row that holds a copy of it (a feature, domain card, weapon, armor, item, heritage feature) or a held
  effect. The runtime sees each one as a `RuntimeSource` with a `key` (its instance identity on the sheet), a `kind`
  (`SourceKind` in `automation/state.ts`) and its `automation`. Resource, counter and state IDs are local to their source.
- **Rule.** One behavior of a source: a trigger, an optional condition and ordered steps. Rule IDs are unique within the
  source. Every player-visible text of a rule (`label`, `texts.button`, `texts.reportTitle`, ...) is explicit data; which
  ones are required depends on the trigger ([Required texts](AUTOMATION_V2_SCHEMA.md#required-texts)).
- **Trigger.** When a rule runs. The kinds (`Trigger` in `schema.ts`) are:

  | Kind | Runs when |
  |---|---|
  | `passive` | Never runs as a workflow. While the source is active its declarations (`resource`, `counter`, `state`, ...) and modifiers (`modify`, `grant`) are read and folded into the sheet's derived values. |
  | `action` | The player presses its button on the sheet (`timing: "action"`), in chat (`visibility`), or in the rest dialog (`timing: "downtime"`/`"rest"`). |
  | `roll` | A roll matches `on` (`any`, `attack`, `damage`, `trait:<Trait>`, `source:<tag>`, ...). `phase: "before"` makes it a roll option in the roll dialog; `phase: "after"` makes it a control on the posted roll's chat card. `activation` is `automatic`, `optional` or (before a roll only) `required`; `audience` says whose roll it reacts to. |
  | `event` | A core-owned notification from `TRIGGER_EVENTS` happens: rests, scene and session changes, damage, effects applied or expired, and others. |
  | `watch` | A boolean `condition` on the sheet state crosses its `edge` (`enter`: false to true, `exit`: true to false). |
  | `claim` | Another character claims it from the chat report of a rule whose `invite` offers it. |

- **Condition.** `rule.condition`, a boolean or an expression. A false condition skips the run (status `skipped`), and
  hides an action from `availableActions`.
- **Step.** One typed instruction (`Step` union in `schema.ts`, `$defs/step` in the schema). Steps declare state
  (`resource`, `counter`, `state`), pay costs (`spend`, `use`), change tracks (`change`), roll (`roll`, `requestRoll`,
  `requestDamage`), ask the player (`choose`, `selectTargets`, `requestAmount`), apply effects (`applyEffect`,
  `removeEffect`), control flow (`branch`, `forEach`, `call`, `require`, `let`) and report (`report`). A step that produces a
  value binds it with `as`; later steps read it as `results.<as>`.
- **Expression.** `{"expr": "..."}` wherever a value may be computed. The language has an explicit grammar and an allowlist
  of roots (such as `actor`, `source`, `resources`, `params`, `results`, `locals`, `event`, `gm`) and functions such as
  `hasEffect(...)`; it never evaluates JavaScript ([Expression grammar](AUTOMATION_V2_SCHEMA.md#expression-grammar-values-and-bounds)).
- **Effect.** A buff or debuff a step applies to a character: `{key, name, kind, duration, stacking, text?, bindings?,
  ends?, while?, automation?, ...}`. `bindings` are evaluated when it is applied and saved on the held instance as `params`;
  its `automation` is a nested source while it is held. It ends by its `duration`, an `ends` condition, a false `while`, a
  `removeEffect` step or the player ([Effect lifecycle](AUTOMATION_V2_SCHEMA.md#effect-lifecycle)).
- **Resource, pool and counter.** A `resource` step declares a numeric value of the source (`{resource: "<id>"}` in costs);
  with `pool` it is a character pool other sources can bind with `bindPool`. A `counter` step declares a use limit with a
  reset period (`per`) that `use` consumes. A `state` step declares any other saved value, changed by `setState`. Core
  tracks (HP, Stress, Hope, Armor, ...) are `{track: "<name>"}` and stay first-class sheet fields.
- **Template and handler.** A catalog's `templates` are parameterized step lists that a `call` step runs; a `handler` step
  runs registered application code by behavior ID with checked arguments. Catalog data cannot register code.
- **Roll option.** A before-roll rule with `optional` or `required` activation: a row in the roll dialog (`texts.name`,
  `texts.option`) whose steps (`rollModifier`, `dualityDice`, `rollDifficulty`, costs) fold into the outgoing roll. An
  automatic before-roll rule whose steps are all `rollModifier` is a passive roll modifier and has no row.
- **After-roll button.** An after-roll rule with `optional` activation: a button on the posted roll's chat card
  (`texts.chatButton`). Automatic after-roll rules run once per sent roll without a button. Each character may apply an
  after-roll rule once per roll unless it is `repeatable`; the host records these per-roll claims.

### Worked example

The entry below is fictional (it is not in `dmmap-daggerheart`); it follows the shape of maintained entries such as
`domain-cards/midnight-spirit.json` and `armor/sparkleweave.json`. Once per scene the player spends a Hope, rolls a d4 and
gains that much Evasion until they next take damage or the scene ends.

```json
{
 "id": "example-ward",
 "name": "Example Ward",
 "automation": {
  "rules": [
   {
    "id": "limits",
    "trigger": { "type": "passive" },
    "steps": [ { "type": "counter", "id": "ward", "max": 1, "per": "scene" } ]
   },
   {
    "id": "cast",
    "label": "Example Ward",
    "trigger": { "type": "action" },
    "texts": { "button": "Raise ward", "reportTitle": "Example Ward" },
    "steps": [
     { "type": "use", "counter": "ward" },
     { "type": "spend", "resource": { "track": "hope" }, "amount": 1 },
     { "type": "roll", "dice": { "count": 1, "sides": 4 }, "label": "Ward die", "as": "die" },
     {
      "type": "applyEffect",
      "effect": {
       "key": "Example Ward",
       "name": "Example Ward",
       "kind": "buff",
       "duration": "scene",
       "stacking": "replaceKey",
       "text": "+{bonus} Evasion until you take damage.",
       "bindings": { "bonus": { "expr": "results.die.total" } },
       "ends": [ { "event": "damage.after" } ],
       "automation": { "rules": [ {
        "id": "evasion",
        "trigger": { "type": "passive" },
        "steps": [ { "type": "modify", "stat": "evasion", "value": { "expr": "params.bonus" } } ]
       } ] }
      }
     }
    ]
   }
  ]
 }
}
```

Line by line:

- `limits` is an unconditional passive rule, the only place a declaration may stand. It declares the counter `ward`: one
  use, reset when the DM ends the scene. It needs no texts because the player never sees the rule itself.
- `cast` is an action rule. Because it has a button and a report, it must set `label`, `texts.button` and
  `texts.reportTitle`; without them both validators reject the entry with code `texts`.
- `use` consumes one use of `ward`. With none left the run fails with `exhausted`; the sheet's dry run (`ruleBlocker`)
  finds this before the click and shows the button disabled.
- `spend` pays 1 Hope. A cost that cannot be paid fails the run (`unpayable`); it is never clamped to a partial payment.
- `roll` rolls 1d4 in the browser and binds a roll handle as `results.die`, whose `total` later steps read.
- `applyEffect` applies the effect to the acting character (no `target`). `bindings.bonus` is evaluated now, so the held
  effect keeps the number, not the expression, and its text is saved as "+3 Evasion until you take damage." for a roll of 3.
  `replaceKey` replaces an earlier `Example Ward` the character holds.
- The effect's own passive rule reads `params.bonus` and adds it to Evasion while the effect is held.
- `ends` removes the effect on the holder's next `damage.after` event; `duration: "scene"` removes it when the DM ends the scene.

At run time:

1. The sheet lists `cast` as an action because its (absent) condition holds, and checks `use` and `spend` in a dry run.
2. On a click, `runAndCommit` (`web/src/daggerheart/automation/surfaces.ts`) calls `runRule`, which copies the sheet state
   and runs the four steps against the copy. The result is `completed` with the staged state and the ordered operations
   `use`, `spend`, `roll`, `applyEffect`.
3. `hostCommit` turns them into one batch and posts it. The host checks the source record the run read (its counter use)
   against the saved sheet and the Hope cost against the current Hope, applies the operations, stores the effect instance (with `id`, `until: "scene"` and
   `params: {bonus: 3}`), posts one "ACTION USED" message titled "Example Ward" with the d4 in its roll strip, and
   broadcasts the changed sheet. The host accepts the d4's face from the browser: rolls are inside the roll trust boundary.
4. While the character holds the effect, the sheet folds its `modify` into Evasion. The next `damage.after` of the holder
   ends it through the effect lifecycle.

### Rule run flow

A rule the browser runs (an action, a roll rule, a browser-run event or watch rule, a claim) runs locally against a copy of
the sheet state and reaches the host as one batch, which the host applies in one transaction or rejects without changing
anything. Some rules are read rather than run: passive rules, `damage.before` mitigations, `effect.expired` consequences
and the event and watch rules the host applies itself.

```mermaid
flowchart TD
  T["Trigger: button, roll, event, watch edge or claim"] --> DR["A sheet button first dry-runs ruleBlocker: leading require steps, uses and costs"]
  DR --> RR["runRule in runtime/api.ts: new Execution copies ctx.state into staged state"]
  RR --> C{"rule.condition holds?"}
  C -- no --> SK["skipped: nothing to commit"]
  C -- yes --> ST["Execution.steps: each step in order through its STEP_HANDLERS entry"]
  ST --> NE["branch, forEach and call run nested step lists on the same staged state"]
  NE --> ST
  ST -- "player cancels a prompt" --> CA["cancelled: nothing to commit"]
  ST -- "a step fails" --> FA["failed: diagnostic with a JSON Pointer into the source"]
  ST -- "all steps done" --> CO["completed: staged state, operations, reports"]
  CO --> RQ["commitRuns builds a CommitRequest in surfaces.ts"]
  RQ --> HB["hostCommit: buildRequestBatch, then commitBatch posts /api/automation/batch"]
  HB --> EP["AutomationBatchEndpoint.handleAutomationBatch holds the server lock for the whole batch"]
  EP --> AP{"AutomationBatch.apply on copies: permissions, expected source records, before values, bounds"}
  AP -- valid --> SV["One store transaction: sheets, chat messages, edited roll, Fear"]
  SV --> PB["publishBatch: roll updates, feature state, ACTION USED messages"]
  PB --> OK["Browser shows the committed sheet"]
  AP -- "Rejection 400, 403 or 409" --> RJ["rejectBatch: nothing saved or broadcast; a 409 carries the latest sheet"]
  RJ --> NO["Player is told nothing was applied; the sheet reloads"]
```

A requested roll is sent before its run commits, so that run commits its staged prefix after the send ("Commit prefix" in
[Sheet UI surfaces](AUTOMATION_V2_SCHEMA.md#sheet-ui-surfaces)); the batch format and checks are in
[Host batch transactions](AUTOMATION_V2_SCHEMA.md#host-batch-transactions).

### Where a step type lives

A step type exists in six places. Tests fail when one of them lacks a type another declares:

```mermaid
flowchart LR
  SJ["automation-v2.schema.json: $defs/step type enum and fields"]
  TS["schema.ts: Step union"]
  RH["runtime/steps/index.ts: STEP_HANDLERS"]
  VA["validate/steps/index.ts: STEP_VALIDATORS"]
  JC["dmmt.online.automation: StepChecks.CHECKS"]
  ED["entry-editor/descriptors.ts: STEPS"]
  VC["validation-conformance.json: shared validator cases"]
  TS -- "compile error: mapped type over Step type" --> RH
  TS -- "compile error: mapped type over Step type" --> VA
  SJ -- "step-types.test.ts" --> RH
  SJ -- "step-types.test.ts" --> VA
  SJ -- "step-types.test.ts and coverage.test.ts" --> ED
  SJ -- "StepChecksTest" --> JC
  VA -- "validation-coverage.test.ts" --> VC
  VC -- "CatalogSourcesConformanceTest" --> JC
```

- `web/src/automation/step-types.test.ts` reads the schema's step enum and requires exactly those keys in `STEP_HANDLERS`,
  `STEP_VALIDATORS` and the entry editor's `STEPS` (with a name, help and summary sentence); `StepChecksTest` does the same
  for the host's `StepChecks.CHECKS`.
- `web/src/entry-editor/coverage.test.ts` requires a descriptor for every field of every step in the schema.
- `web/src/automation/validation-coverage.test.ts` requires a case in
  `src/test/resources/daggerheart/automation-v2/validation-conformance.json` for every validator message; the Java side runs
  the same cases, so both validators give identical codes and messages.

To add one, follow [Add a step type](DEVELOPMENT.md#add-a-step-type); the other recipes are under [Recipes](DEVELOPMENT.md#recipes).

### Reading order

The [schema reference](AUTOMATION_V2_SCHEMA.md) is long; read these sections first, in this order:

1. [Rules, source scope and templates](AUTOMATION_V2_SCHEMA.md#rules-source-scope-and-templates): triggers and templates.
2. [Ordered step primitives](AUTOMATION_V2_SCHEMA.md#ordered-step-primitives): the contract of every common step.
3. [Expression grammar, values and bounds](AUTOMATION_V2_SCHEMA.md#expression-grammar-values-and-bounds): what it may read.
4. [Effect lifecycle](AUTOMATION_V2_SCHEMA.md#effect-lifecycle) and [Roll pipeline](AUTOMATION_V2_SCHEMA.md#roll-pipeline).
5. [Runtime](AUTOMATION_V2_SCHEMA.md#runtime) and [Host batch transactions](AUTOMATION_V2_SCHEMA.md#host-batch-transactions).
6. [Sheet UI surfaces](AUTOMATION_V2_SCHEMA.md#sheet-ui-surfaces): rules on the sheet, in the roll dialog and in chat.
7. [Persisted automation state](AUTOMATION_V2_SCHEMA.md#persisted-automation-state) and
   [Required texts](AUTOMATION_V2_SCHEMA.md#required-texts) before writing data.

Look up the other sections as an entry needs them; the author's guide is [DAGGERHEART_DATA.md](DAGGERHEART_DATA.md#automation-rules).

## Status and purpose

This document records the design contract of the Daggerheart automation model ("automation v2") and its principles. Its
technical contract (shapes, triggers, steps, expressions, validation) is in `docs/AUTOMATION_V2_SCHEMA.md`; the user-facing data
reference is `docs/DAGGERHEART_DATA.md`.

**Current state.** Every maintained catalog is a `version: 2` envelope and every automated entry carries a `rules` block. The
browser and the Java host run only this runtime. The earlier automation format ("version 1": automation without `rules`) is
retired: nothing converts or runs it. A catalog source, sheet row or stored effect that still carries it is kept as it is, runs
nowhere and shows a visible diagnostic (`v1-source` in the compendium and catalog loader, a notice on the sheet).

The goal is that adding or extending content which uses an existing behavior requires catalog JSON changes only. A genuinely new mechanical primitive may require code once, but it must be reusable by other content and must not be keyed to one feature's name or ID.

## Scope and design principles

- Keep the engine Daggerheart-specific.
- Support classes, subclasses, domain cards, features, ancestries, communities, items, weapons, armor, consumables, transformations, and other supported catalog sources.
- Replace parallel automation fields and `conditional*` variants with a unified, validated rules/workflow model. Rules have triggers and conditions and can execute ordered steps whose named outputs feed later steps.
- Provide reusable, parameterized behavior handlers and templates that can be composed and attached to any supported catalog source. A second feature with different names and parameters must be able to reuse a handler without feature-specific code.
- Use a small, readable expression language for formulas and conditions. Parse it with an explicit grammar and an allowlist of values and operations; never evaluate JavaScript or other arbitrary scripts from catalog data. Workflow iteration must be bounded by a selected collection or other finite input.
- Keep generic state namespaced by source, with generic entities and modes for concepts such as companions, summons, stances and forms. Keep core character tracks such as HP, Stress, Hope and Armor first-class. Migrate existing saved state without losing its meaning.
- Prefer generic configurable UI components for migrated behavior. Preserve current functions, labels, placement and interaction flow; minor visual differences are acceptable. Retire bespoke feature views when their behavior has migrated.
- Make invalid configuration fail visibly with an actionable error identifying the catalog entry and field. Do not silently skip an invalid rule or return a success-shaped fallback.

The schema reference fixes the v2 JSON shapes, TypeScript types and language-neutral contract for future Java consumers. Changes to that shared contract must be explicit; examples in future implementation discussions are not a reason to change its semantics implicitly.

## Catalog and editor contract

- Catalogs use the `version: 2` envelope. A source is an automation block when it has its own `automation.rules`; the loaders
  (`loadCatalogSources`, `loadCompendiumFile` in the browser, `CatalogSources` on the host) validate every such block and report a
  source without `rules` with the `v1-source` diagnostic instead of running it. `loadCatalogSources` rejects any envelope version but 2.
- Catalog entries are edited in the DM compendium's [entry editor](CATALOG_EDITOR.md), which saves straight into the entry's file, or by editing the maintained JSON files directly; the host loads and validates them with file/entry/field diagnostics.
- This contract does not add a separate runtime homebrew-pack system or an in-app visual workflow builder.

## Schema reference and foundation boundary

The normative shapes, TypeScript types, trigger and step semantics, expression language, validation errors and test guidance
live in the focused [automation v2 schema reference](AUTOMATION_V2_SCHEMA.md). Work that consumes or produces automation data
consults the relevant sections rather than duplicating the specification here.

## State, workflows and execution

### Workflow model

An action can consist of ordered, typed steps such as choosing an option, selecting targets, rolling, spending a resource, applying an effect, creating an entity, branching on a result, or iterating over a finite target list. Steps can publish named results for later steps. Shared templates can accept parameters and compose other templates, subject to validation that prevents cycles or unbounded execution.

Standard effects and simple behaviors should use declarative JSON primitives. A complex workflow may remain implemented in code only behind a generic, reusable handler with explicit parameters. The handler must be selected by behavior type, not a hard-coded class/card/feature name. Its behavior must be reusable under a different feature name and from different supported source categories.

### Character and host state

Move feature-local flags/counters into generic source-namespaced state; represent reusable entities (for example companions) and active modes (for example stances or forms) through generic structures. Preserve core tracks and existing user data. Add persistence migration and compatibility tests before deleting legacy state fields. The saved shape, source-instance identity, legacy mapping and the fields that remain legacy-only are specified in the schema reference's [Persisted automation state](AUTOMATION_V2_SCHEMA.md#persisted-automation-state); a behavior migration switches its source to read and write that state and then removes the legacy field.

### Online Play transaction boundary

Execute workflow choices, calculations and steps locally in the browser against its current snapshot. Submit one batch to the host for a complex action; do not make a host round trip for each step. The host validates generic commit invariants against current authoritative state, including actor/target permissions, supported operations, resource bounds, and stale/impossible state changes. Apply a valid batch atomically; reject the whole batch with an actionable error if validation fails.

The agreed trust boundary is that the host does **not** independently recalculate client-provided rolls or their derived outcomes at commit. This avoids extra round trips but means the host trusts the client for those values. Keep this explicit in the transaction contract and tests; do not accidentally claim the host is authoritative for roll results.

If the HTTP/WebSocket contract changes incompatibly, update `OnlineProtocol.VERSION`. The browser is served by the host it talks to, so no client compares the version; reloading the page picks up the matching client. Do not change the separate DM Link compatibility version for an unrelated Online Play change.

## Behavior ownership decisions

These boundaries say which behavior JSON owns and which stays in code; they are not permission to leave feature-name branches in shared code.

### Declarative JSON behaviors

Use generic JSON primitives, without behavior-specific handlers, for:

- ancestry feature choices and their catalog validation;
- permanent/reversible stat and track grants such as Vitality;
- Warlock's level-based die progression and result threshold;
- Druid's Elemental Channel and Aura actions where existing effects express them;
- Slayer Die reroll predicates and dice-pool editing.

Other ordinary actions, modifiers, resources, choices, costs, uses and conditions should likewise use the generic rule model whenever its existing primitives express the behavior.

### Reusable code-backed behavior handlers

These may keep specialized workflow implementations, but their behavior must be exposed as reusable, parameterized handlers—not one-off feature-name switches:

- Wildshape transformation workflow; JSON defines and extends forms, traits, Evasion, attacks/damage, features, costs and durations.
- Companion lifecycle and training; JSON defines stats, attacks, upgrades, costs and recovery rules.
- Card borrowing such as Copycat; JSON defines eligible cards/levels, costs, use limits and expiration.
- Multi-target dice workflows such as Deathrun/Bone-Valor; JSON defines dice, limits, target rules and supported costs/effects. Another feature must be able to reuse this handler with different values.
- Brawler stance/Focus workflows; JSON defines options, modifiers, dice, costs and resets.
- Complex Splendor actions; JSON defines availability, costs, target rules, limits and supported outcomes.
- Sorcerer card-vaulting/benefit selection and Blood Hunter paired Mutagen choices; JSON defines eligible options, costs, limits, scaling and expiration.
- Linked cross-actor/campaign grants and shared resources, including Witch and Invisibility workflows; JSON defines payloads, eligibility, ownership/linkage, costs and lifetime.
- Host-owned roll modification such as Help Ally; JSON defines eligible roll contexts, dice, costs, alternatives and consumption.
- Party-scoped feature grants; JSON defines the source, grants and recipient rules.
- Reactive armor state transitions and Arcana Sage resource-overflow behavior; JSON defines the watched condition/threshold, payload and lifetime/consequence.
- DM Custom Effects as a reusable typed effect system; JSON presets and combinations use existing effect primitives. A genuinely new effect kind requires one reusable code primitive.
- Character creation/level-up (Mancer) as a reusable constrained progression wizard; JSON defines applicable steps, choices and supported prerequisites.

Each handler must demonstrate reuse from a differently named feature with changed parameters, not just preserve the original feature.

### Core rules and integration boundaries

- Keep death-state resolution, rest lifecycle, damage resolution/severity application, and host sheet-security/save restrictions code-owned. JSON may configure supported death-move lists/effects, rest moves/slots/resets, damage thresholds and feature-specific mitigations, but it does not replace core state transitions or host security policy.
- Keep Demiplane parsing/reconstruction as a code-owned external-format adapter. Move recurring aliases and field mappings to configuration where useful; do not model the importer as an automation feature.

## Change acceptance criteria

Every new or changed behavior must:

1. Use the same user-visible functions, labels, placement and interaction flow as the surrounding sheet; document any unavoidable minor visual difference.
2. Demonstrate that a differently named feature can use the same JSON primitive or reusable handler with changed parameters and no feature-specific code changes.
3. Validate configuration and persisted state; reject invalid or stale host batches atomically and visibly.
4. Keep the TypeScript validator and runtime and their Java host ports in step (shared conformance fixtures under `src/test/resources/daggerheart/automation-v2`).
5. Pass focused tests and the relevant browser/Java checks. For browser code/assets, run `mvn process-resources` from the repository root (it builds `web`) before running the Java app.

## Current implementation references

- Runtime and sheet dispatch: `web/src/automation/evaluate.ts`, `runtime/`, `web/src/daggerheart/automation/dispatch.ts`; validation: `validate/`; catalog loading: `catalog.ts` and `web/src/daggerheart/catalog-loader.ts`.
- UI surfaces: read models, widgets, interaction providers and roll-event producer in `web/src/daggerheart/automation/surfaces.ts`, `widgets.ts`, `interactions.ts` and `web/src/automation/roll-event.ts`; live-sheet and roll-dialog integration with the injected commit callback in `web/src/daggerheart/sheet/` (`automation-context.ts`, `sheet-actions.ts`, `roll-panel.ts`, `posted-roll.ts`, `roll-triggers.ts`).
- Character data and persisted feature state: `web/src/daggerheart/data.ts`, `web/src/daggerheart/persist.ts`; source-namespaced state: `web/src/daggerheart/automation-state.ts`.
- Sheet and specialized workflow views: `web/src/daggerheart/view.ts` and adjacent `*-view.ts` / feature modules.
- Java host: `src/main/java/dmmt/online/automation` (validator, evaluator) and the rule classes in `src/main/java/dmmt/online/`.
- Catalog data reference: `docs/DAGGERHEART_DATA.md`; technical contract: `docs/AUTOMATION_V2_SCHEMA.md`.
- Online Play and protocol invariants: `docs/ARCHITECTURE.md`, `docs/ONLINE_PLAY.md`.
