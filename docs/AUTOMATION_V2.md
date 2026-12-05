# Daggerheart automation v2: design contract

## Status and purpose

This document records the design contract of the Daggerheart automation model ("automation v2") and its principles. Its
technical contract (shapes, triggers, steps, expressions, validation) is in `docs/AUTOMATION_V2_SCHEMA.md`; the user-facing data
reference is `docs/DAGGERHEART_DATA.md`.

**Current state.** Every maintained catalog is a `version: 2` envelope and every automated entry carries a `rules` block. The
browser and the Java host run only this runtime. The earlier automation format ("version 1": automation without `rules`) is
retired: nothing converts or runs it. A catalog source, sheet row or stored effect that still carries it is kept as it is, runs
nowhere and shows a visible diagnostic (`v1-source` in the compendium and catalog loader, a notice on the sheet). The task history
of the migration is in git and `docs/AUTOMATION_V2_EXECUTION.md`.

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
- The former in-app **Edit JSON catalogs** editor is not part of the target and has been removed (task E), including its entry points and obsolete documentation. Contributors edit the maintained JSON catalog files directly; the host still loads and validates them directly with file/entry/field diagnostics, and the DM compendium's append-only **Customize copy** remains. A future editor may be redesigned for v2; it is not a deliverable here.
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

If the HTTP/WebSocket contract changes incompatibly, update `OnlineProtocol.VERSION` and preserve the existing compatibility check and actionable mismatch behavior. Do not change the separate DM Link compatibility version for an unrelated Online Play change.

## Behavior ownership decisions

These are migration boundaries, not permission to leave feature-name branches in shared code.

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

Each handler migration must demonstrate reuse from a differently named feature with changed parameters, not just preserve the original feature.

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
