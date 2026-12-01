# Daggerheart automation v2: design contract and implementation backlog

## Status and purpose

This document records the agreed target for replacing the current Daggerheart automation model and orders the work so it can be delivered in bounded tasks by multiple contributors. Task A's schema foundation has isolated TypeScript validation/conversion APIs and a shared JSON Schema; it does not activate a v2 runtime. Its technical contract is in `docs/AUTOMATION_V2_SCHEMA.md`. Task B adds source-namespaced saved state (`automationState`) and per-sheet row instance IDs, mirrored from the legacy feature fields without changing behavior. Task C adds an isolated v2 expression and workflow runtime with minimal sheet dispatch beside the v1 engine. **D1 is implemented:** generic sheet/roll UI surfaces provide interactive inputs, stage and fold roll operations, and hand runs to an injected commit callback. Host-backed atomic commit wiring and the remaining gaps are assigned below; D1 itself does not define a commit or wire protocol. Until migration is complete, `docs/DAGGERHEART_DATA.md` describes live behavior and the maintained catalogs and existing browser/host loaders continue to use their version-1 envelope.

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

- Advance the catalog envelope from `version: 1` to `version: 2` for the unified automation model.
- Automatically convert supported v1 catalogs on load, preserving existing behavior and data. Conversion must be covered by fixtures and tests; errors must identify unsupported or ambiguous input rather than discarding it.
- The foundation uses per-source structural discrimination: a source with its own `automation.rules` is v2; otherwise it is v1. A v1 envelope may mix these source blocks during migration and advances to v2 only after the last v1 source converts. `loadCatalogSources` reports unsupported legacy sources separately; strict `loadCatalog` rejects incomplete conversion. Version-2 envelopes reject v1-shaped sources. These isolated foundation APIs do not replace the live v1 app loaders. Task C's runtime can run v2 sources beside v1 sources, but maintained catalogs stay v1 until their migration tasks wire the affected UI and host surfaces.
- The former in-app **Edit JSON catalogs** editor is not part of the target and has been removed (task E), including its entry points and obsolete documentation. Contributors edit the maintained JSON catalog files directly; the host still loads and validates them directly with file/entry/field diagnostics, and the DM compendium's append-only **Customize copy** remains. A future editor may be redesigned for v2; it is not a deliverable here.
- This contract does not add a separate runtime homebrew-pack system or an in-app visual workflow builder.

## Schema reference and foundation boundary

The normative v2 shapes, TypeScript types, trigger and step semantics, expression language, validation
errors, conversion subset and test guidance live in the focused
[automation v2 schema reference](AUTOMATION_V2_SCHEMA.md). Task A owns that technical contract; tasks
that consume or produce v2 data must consult the relevant sections rather than duplicating the full
specification here. The isolated foundation and task C runtime do not change the current
version-1 catalog loaders. Its primitive set and converter cover only a subset of the maintained
catalogs; task A2 completes coverage and defines v1/v2 coexistence before dependent runtime, state and
host work starts.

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

## Migration acceptance criteria

Every migrated behavior must:

1. Preserve existing mechanical behavior, costs, limits, persistence and available interactions, with parity tests for the prior behavior.
2. Use the same user-visible functions, labels, placement and interaction flow; document any unavoidable minor visual difference.
3. Demonstrate that a differently named feature can use the same JSON primitive or reusable handler with changed parameters and no feature-specific code changes.
4. Validate configuration and persisted state; reject invalid or stale host batches atomically and visibly.
5. Remove the replaced feature-specific implementation and update directly related data/user/technical documentation.
6. Pass focused tests and the relevant browser/Java checks. For browser code/assets, run `npm run build` in `web`, then `mvn process-resources` from the repository root before running the Java app.

## Dependency-ordered implementation backlog

The tasks below are intentionally bounded. A task may be split further, but a contributor must not redefine a shared contract already fixed here without updating this document and coordinating dependent work.

| ID | Task | Depends on | Exit criteria |
|---|---|---|---|
| A | **Define v2 schema, validator and v1 converter.** Specify the unified rule/step/template shapes, safe expression grammar, supported primitives and actionable diagnostics. Add representative catalog fixtures and v1-to-v2 conversion tests. | This contract; own [schema reference](AUTOMATION_V2_SCHEMA.md) | Invalid inputs report a precise path/reason; valid v1 fixtures convert without losing semantics; catalog version handling is covered. |
| A2 | **Complete schema coverage and v1/v2 coexistence.** Map every v1 automation field to a v2 primitive, a reusable handler owned by a later task, or core-owned configuration. Define how v1 and v2 sources coexist so one source can migrate without converting its whole catalog file. Extend the schema with: generic primitives for v1 mechanics that have none (incoming-damage mitigation, action/attack rolls, advantage/disadvantage and Duality-die changes, spellcast difficulty, damage rolls and damage rules, weapon profiles, attachments, reloading, rest/death-move configuration, Fear changes, roll tables, chat rolls); handler parameters that carry typed definitions (effects, rules, optional fields, enumerations, catalog references) with load-time validation; templates shared across catalog files; persisted choices/state, entity and mode lifecycle, and expression access to them; data-driven choice options, expression-valued selection bounds and entity targets; state-watch and effect-lifecycle triggers plus effect end conditions; `forEach` result collection and array aggregation; expression access to equipment, cards, class/ancestry/community and effects through stable identifiers; and presentation hints required for UI parity. Add a test that loads every `dmmap-daggerheart/*.json` entry and records the converted count, which may only increase. | A; own [schema reference](AUTOMATION_V2_SCHEMA.md) | Every v1 field has a documented v2 mapping or named owning task; entries using only generic mechanics convert, and the coverage test lists each remaining unconverted entry with its owning task; the coexistence strategy is specified and tested; the schema reference documents every extension. |
| B | **Implement generic persisted state and migration.** Add source-namespaced state, entity/mode structures and migrations for existing feature state. Keep core tracks first-class. | A2 | Round-trip, legacy migration, isolation between sources/instances, and load/save tests pass. |
| C | **Implement expression, rule and workflow runtime.** Evaluate triggers/conditions, named step outputs, branches, finite iteration and composable parameterized templates. Enforce type/shape validation and bounded execution. | A2; read schema reference expressions, steps and templates | Unit tests cover formulas, conditions, step composition, invalid references, and termination bounds. |
| C2 | **Converter coverage for runtime-backed primitives.** Re-triage every v1 field owned by C in the inventory. Convert each one whose v2 target the C runtime already executes, proving parity by comparing the v1 engine with staged v2 runtime results. Add only small generic schema or expression extensions needed for that conversion. Reassign fields whose parity requires roll, choice or amount UI to D, and fields that require host-applied commits to G. Reassign anything else to a named later task. Report larger schema gaps instead of working around them. | C; may run beside D (disjoint files: converter, inventory, coverage test, schema reference) | No inventory field remains owned by C. Every reassignment names its blocker. The converted-entry floor rises, and newly converted fields have v1/v2 parity tests. |
| D1 | **COMPLETE — implement generic configurable UI surfaces.** Render workflow actions, choices, options, reports and state using shared widgets; supply interactive choices, amounts, requested rolls, targets and entities; provide roll-dialog options and self-audience after-roll controls. Hand staged results to an injected commit callback; do not define a commit or batch protocol. | C, C2; may run beside G1 (disjoint files: sheet UI/view modules and new UI widgets) | Generic UI behavior and interactions are tested; a configured feature works without a bespoke view; producer and reconstruction tests cover every `event.roll` field, including weapon, damage-source and spell-source identity. |
| D2 | **INCOMPLETE — convert D-owned inventory fields with sheet/dialog parity.** Conditional action costs, inline quantity, die-size/numeric selectors, Experience substitution/refunds, source/action roll identity and pre-send Spellcast difficulty are supported. Trait selectors still reject: v2 passive trait modifiers do not reach sheet totals, so defaults, previews and rolls can differ. Inline options and selected v2 Experience refunds also block when another v2 source has an active passive stat modifier; same-source combinations reject during conversion. Remaining work also covers effect-option/counter display, outgoing action/damage-dialog configuration and propagation (including multiplier and maximize-die), and inherited option/trigger overrides. Preserve v1 labels, placement, previews, availability, cancellation, confirmation order and reporting. | D1; must not run beside G2 (both edit converter and inventory) | Supported fields have mechanical and actual rendered v1/v2 sheet/dialog parity tests, including composition and boundary cases. Every remaining D mapping is implemented or has an explicitly agreed concrete blocker; ownership alone is not completion. No lossy acceptance or reassignment to finished A2; coverage remains monotonic. |
| E | **Remove the legacy catalog editor.** Remove its UI entry points and obsolete editing paths/docs; retain direct JSON catalog loading and validation. No replacement editor is included. | A | No old editor entry point remains; catalog and automation validation errors remain actionable through the supported runtime/tooling. |
| F | **Pilot: migrate Brawler and finish D1/G1 sheet integration.** Express stance definitions and supported Focus/stance behavior through v2 modes and reusable handlers. Connect D1's commit callback to G1 with one atomic multi-run path; include state-changing v2 option runs inside a requested roll in the outer workflow batch rather than committing them separately (D1 blocks them until this path exists). Add manual v2 resource adjustment, show G1 `automationRolls` on chat messages, and pass party members to `sheetContext` so `selectTargets` can offer allies (move host-linked target integration to K if it is required). Own the generic sheet display of v2 modes and reports for item-use/mode changes; J owns entity display and entity-change reports. | B, C, D1, G1; K only if selectTargets needs host-linked targets; read relevant schema reference rules, state and steps | Existing Brawler behavior passes parity tests and a differently named mode feature reuses the handler; D1/G1 multi-run commits are atomic, including requested-roll option state; manual resource changes and chat automation-roll reports work; target candidates include the supplied party; mode display/report behavior is covered. |
| G1 | **Implement atomic host batch transactions.** Define the batch operation contract from the runtime's staged results, the browser-side commit function, generic host validation, stale-state rejection, and all-or-nothing commit. Test the agreed client-trusted roll boundary and update `OnlineProtocol.VERSION` only if the wire change is incompatible. | A2, C, C2; may run beside D1 (disjoint files: host Java, protocol, browser batch client) | No per-step host round trips; valid batches commit once; invalid/stale batches change no state and return actionable errors. |
| G2 | **Implement host-authoritative posted-roll automation and convert G-owned inventory fields.** Add host-applied changes to posted rolls (modifier, outcome, difficulty, Duality dice, damage dice rules, event-roll dice edits and damage adjustment); persist per-source/rule/roll claims for manual and automatic triggers on the host; and support ally/any after-roll triggers, including the sheet-derived identity data required on the roll message. Own host-generated chat follow-up actions (`followUpAction`, Thought Delver): bind the originating action/source, authorize use and persist claims; D2 integrates the generic chat control after this contract exists. Complete the G inventory's host-only effect/pool initialization, expiry/consumption and transactional post-roll resource/item/Fear consequences using G1 batches, without reclassifying ordinary outgoing-roll UI as host work. `RollDetail` currently does not transmit kept/dropped dice, so the host contract must decide how edits treat that missing information. Assess `RemoteCompatibility.VERSION` for any wire change and bump it only if the remote contract changes incompatibly. | G1, D1; after D2 (both edit converter and inventory) | Posted-roll changes are host-authoritative; manual/automatic and follow-up claims survive reconnect/duplicate delivery; unauthorized follow-ups and stale effect/resource transactions change nothing; ally/any triggers use validated identity data; no G-owned inventory field remains; coverage rises with v1 host parity tests; protocol compatibility and versioning are tested/documented if changed. |
| H | **Pilot: migrate Deathrun/Bone-Valor.** Use a reusable multi-target dice handler with parameterized dice, costs, targets and effects; remove the Deathrun-only path. | F, G1; read schema reference roll, target and handler shapes | Existing feature passes parity tests; a differently named multi-target feature reuses the handler with altered JSON parameters. |
| I | **Migrate straightforward JSON behaviors.** Move ancestry choices, Vitality, Warlock progression, Druid Channel/Aura and Slayer Die rerolls to generic primitives. | F; read relevant schema reference rule/step shapes | Tests demonstrate each behavior is driven by data and no feature-name branch remains. |
| J | **Migrate transformation, companion and card workflows.** Migrate Wildshape/forms, companion lifecycle/training, Copycat and Sorcerer/Mutagen workflows using the approved handler boundaries. Own v2 entity display and entity-change reports; coordinate with F on generic mode display and item-use/mode/entity reports. | F, H, D1; read relevant schema reference handler and step shapes | Existing interactions pass; each handler has a reuse fixture under a different source/name; entity and mode behavior is visible/reported without feature-specific UI. |
| K | **Migrate host-linked, reactive and custom-effect workflows.** Migrate Splendor, Witch/Invisibility linked grants, Help Ally, party grants, reactive armor, resource-overflow handlers and the typed DM Custom Effects lifecycle to generic parameterized host/browser paths. | G2, H; read relevant schema reference handlers, effects and resource handles | Cross-actor ownership, lifecycle, authorization, atomicity and reuse tests pass. |
| L | **Migrate core-rule extension points and progression.** Keep core state transitions in code while moving supported death/rest/damage options to configuration; add v2 rest/downtime actions to the rest dialog and support `adjustDamage`; make Mancer progression data-driven and external-import aliases configurable. Own Doomsday's missing scar/core-state mutation and healing-floor support, composed with bounded repeated local rolls, Stress clearing and terminal effects; this is not a host-linked grant merely because it applies an effect. | B, C, D1, H; read relevant schema reference events and workflow shapes | Core invariants remain code-owned; rest/downtime and damage options plus progression/import cases have parity and validation coverage. Doomsday tests preserve marked-slot double-roll/highest, stopping on 12, scar accumulation, healing floor and cancellation/terminal outcomes using reusable core-state operations. |
| M | **Integration, cleanup and documentation.** Fix B's known persisted-state per-source map overflow: never silently truncate a full resources/counters/state/modes map or skip a migrated slot; preserve prior state and report an actionable problem. Add boundary tests for legacy mirror construction and v2 seeding into a full map. Publish a runtime expression-evaluation API and replace D1's trial-run probe in `surfaces.ts`. Remove migrated legacy fields/branches/views only after replacement coverage exists. Update `docs/DAGGERHEART_DATA.md`, user/Online Play docs and compatibility documentation to describe the actual shipped format. Run focused and full relevant suites. | B, C, D1, D2, E–L, G2 | Per-source state overflow is handled atomically and visibly; tests cover both boundary paths; surfaces evaluate expressions through the public API; no stale v1-only claims, dead special paths or undocumented user-visible changes remain; builds/tests pass. |

### Multi-agent coordination

- Assign one lead to own A and A2, the shared TypeScript/Java contracts, integration and this document.
- Do not let independent agents edit shared schema/runtime/protocol files concurrently. Parallelize migrations only after the pilot interfaces are stable, with one behavior family and disjoint owned files per task.
- Give each implementation task this contract plus its exact backlog row, dependencies, owned files, acceptance tests and explicit non-goals. Require changes to pass locally before integration.
- Integrate frequently. If a behavior cannot fit the agreed generic handler or primitives, stop and propose a reusable extension to this contract before adding a feature-specific exception.
- Keep this document as the durable source of truth for design; use issues or pull requests for task execution status rather than adding a progress log here.

## Current implementation references

- Current automation interpreter: `web/src/daggerheart/engine.ts`; isolated v2 runtime and sheet dispatch: `web/src/automation-v2/evaluate.ts`, `runtime.ts`, `dispatch.ts`.
- v2 UI surfaces (D1): generic read models, widgets, interaction providers and roll-event producer in `web/src/automation-v2/surfaces.ts`, `widgets.ts`, `interactions.ts`, `roll-event.ts`; live-sheet and roll-dialog integration with the injected commit callback in `web/src/daggerheart/v2-sheet.ts`.
- Character data and persisted feature state: `web/src/daggerheart/data.ts`, `web/src/daggerheart/persist.ts`; generic source-namespaced state and its legacy mirror: `web/src/daggerheart/automation-state.ts`.
- Current sheet and specialized workflow views: `web/src/daggerheart/view.ts` and adjacent `*-view.ts` / feature modules.
- Current automation catalog reference: `docs/DAGGERHEART_DATA.md`; v2 technical contract: `docs/AUTOMATION_V2_SCHEMA.md`.
- Online Play and protocol invariants: `docs/ARCHITECTURE.md`, `docs/ONLINE_PLAY.md`.
