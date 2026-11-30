# Daggerheart automation v2 schema reference

This is the normative technical reference for the isolated v2 schema foundation. It defines catalog
shapes, validation and conversion semantics for tasks that consume or produce v2 automation data.
It does not mean that v2 is wired into the live catalog loaders, runtime, persistence, editor or host.
Its primitive set and converter currently cover only a subset of the maintained catalogs; backlog task
A2 extends them and defines v1/v2 coexistence.
The product-level design decisions and dependency-ordered backlog remain in
[`AUTOMATION_V2.md`](AUTOMATION_V2.md).

## Contract

### Artifacts and load boundary

- `src\main\resources\daggerheart\automation-v2.schema.json` is the shared Draft 2020-12 structural schema, also available as a Java classpath resource. `web\src\automation-v2\schema.ts` fixes the matching TypeScript types. There is no Java validator/converter or change to a live catalog endpoint in this foundation.
- `loadCatalog(input, options?)` in `web\src\automation-v2\catalog.ts` accepts JSON text or a parsed JSON value. It converts supported version-1 input, validates version-2 input, and returns an independent version-2 document. Missing, string-valued and unsupported versions fail; no version is guessed. `convertV1Catalog` accepts only version 1; `validateCatalog` accepts only version 2 and validates without mutating its argument.
- JSON text loading rejects duplicate keys, including escaped spellings of the same key. Errors throw `CatalogValidationError` with `diagnostics[] {path, code, message, category?, entryId?, entryName?}`. `path` is an RFC 6901 JSON Pointer; expression errors additionally identify a 1-based column. No coercion, automatic defaults, dropped properties or partial converted result are returned.
- The envelope is `{format: "dmmap-daggerheart", version: 2, category, label?, entries, templates?}`. Categories remain the nine existing categories; subclasses remain entries in `classes`. Entry `id` and `name`, nested `features[]`/`spells[]` names, and all their explicit `automation` positions are checked.
- Automation, steps, triggers, templates, expressions and handler signatures are closed shapes: unknown fields are errors. Non-automation catalog/entry metadata remains opaque JSON and is preserved, including artwork, category statistics, stable editor identities and `_editorOriginal` snapshots. Arbitrary metadata containing an `automation` key is **not** an executable source. This schema is not a replacement for all category-specific content validation.
- Do not feed the result to the legacy `engine.ts`, sheet persistence or host catalog loader. Wiring v2 execution, saved-state migration, UI, editor removal and host commits remains in the subsequent tasks. There is no Online Play or DM Link wire change or version increment here.

### Rules, source scope and templates

An automation block is `{rules: Rule[], notes?: string[], texts?: Texts}`. A rule is
`{id, trigger, condition?, label?, description?, texts?, steps}`. `notes` are non-executable
table guidance. `texts` retains the existing presentation-only fields, allowed placeholders and
cost-appending semantics from `DAGGERHEART_DATA.md`; unknown fields/placeholders now fail validation.
User-invoked rules require a label. Conditions are booleans or `{expr: "..."}`, never truthy strings.
An intentionally empty action is valid and retains its normal labeled "used" report; it is not an
invalid-configuration fallback.

| Trigger | Meaning |
|---|---|
| `{type: "passive"}` | Collect declarations and reversible modifiers while the source is active; never spend, roll or perform an action on a render. |
| `{type: "action", timing?, visibility?}` | Explicit invocation. `timing` is `action` (default), `downtime` or `rest`; `visibility` is `sheet` (default), `chat` or `both`. Timing and presentation do not grant extra rest slots. |
| `{type: "roll", phase, on, activation, audience?, scope?, defaultOn?, section?}` | `phase` is `before` or `after`; `activation` is `automatic`, `optional` or before-roll `required`. `audience` defaults to `self`, with `ally` and `any` supported. `defaultOn` is only for optional before-roll choices; `section` (`result`, `feature`, `other`) is only for after-roll controls. |
| `{type: "event", event}` | Core-owned lifecycle notifications: `source.acquired`, `source.removed`, `character.created`, `character.leveled`, `rest.completed`, `scene.ended`, `session.started`, `damage.before`, `damage.after`. They configure extensions, not replacement core state transitions. |

Roll `on` accepts `any`, `duality`, `trait`, `action`, `reaction`, `attack`, `damage`, `spellcast`,
`trait:<Trait>` or `source:<exact source tag>`. `action` excludes reactions and damage;
`duality` includes action/reaction Duality rolls, not plain/damage rolls. `trait` requires a trait.
Roll `scope` is `any` (default), `sourceWeapon`, `primaryWeapon`, `secondaryWeapon` or `anyWeapon`;
weapon scopes exclude unrelated spell-damage rolls. `sourceWeapon` means the originating weapon,
not whichever weapon is equipped first. An after-roll rule has one claim per source/rule/roll;
this does not bypass its configured counters or imply an implemented host transaction.

Resource and counter IDs are **source-local**, not new global sheet keys. The eventual source/instance
identity and its persistence are supplied by task B, not inferred from a feature's display name.
An explicit resource handle can be passed to a template/registered handler for cross-source work;
there is no implicit fallback to another source's pool. Core tracks stay first-class.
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
there is no implicit cross-file template lookup or homebrew-pack loader.

`ValueType` is `number`, `boolean`, `string`, `actor`, `roll`, `entity`, `effect`, `resource`,
`{array: ValueType, maxItems: 1..1000}`, or `{object: {field: ValueType}}`. Object fields are exact.
Arrays are homogeneous and bounded; empty array arguments adopt their declared element type.
Handle types are distinct from strings and arbitrary JSON objects.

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
| `counter {id, max, per}` / `use {counter}` | Declare and consume a shared use limit. `per` is `rest`, `shortRest`, `longRest`, `scene` or `session`. A long rest satisfies short-rest/rest limits; scene limits also reset on rests/new sessions; session limits only on new sessions. Reconnects reset nothing. |
| `modify {stat, value}` | Passive additive stat modifier, including `trait.<Trait>`, all `traits`, `thresholds`, Evasion, Armor Score and Proficiency. |
| `grant {stat, amount, lifetime}` | Capacity/stat grant. `lifetime: "source"` is passive and reversed on removal; `"permanent"` is an explicit non-passive grant. This declares intent, not a new persistence implementation. |
| `spend {resource, amount}` | Pay a nonnegative cost: mark HP/Stress/Armor; subtract Hope/custom points. Unpayable costs fail, never clamp to a partial payment. |
| `change {resource, operation, amount, target?, as?}` | `gain` adds Hope/custom points; `clear` reduces marks/Hope/custom points; `mark` marks HP/Stress/Armor or subtracts custom points; `set` assigns a bounded value. `"all"` is only for clear/mark. Respect track caps, HP healing floors and core state rules. `as` returns the actual nonnegative amount changed, not the requested amount. An explicit actor target requires an explicit core track, not an ambiguous local pool. |
| `consumeItem {amount}` | Consume whole units of the inventory source after a successful invocation; invalid on non-inventory/effect sources. |
| `roll {dice, label?, as}` | Roll the explicit pool, returning a `roll` handle. `dice` is `{count, sides, bonus?}`; no random expression functions or implicit Proficiency multiplication. |
| `rollModifier {value?, dice?}` | Add at least one flat/dice contribution to the current roll, before or after as selected by its trigger. Before-roll selection computes contributions against the pre-payment roll snapshot; combined costs/uses are checked before submission. |
| `rollOutcome {outcome}` | Change a noncritical Duality outcome to Hope/Fear, not dice, total or automatic Hope rewards. Critical resolution stays core-owned. |
| `editDice {roll, operation, where, value?, as?}` | Select from the finite referenced roll pool using a boolean `where` predicate with `die` in scope. `reroll`, `double`, `set` or `remove` edits only selected dice; only `set` takes `value`. Preserve unaffected dice and provenance. This is the declarative surface for dice-pool/reroll predicates, not a feature-specific handler or implemented roll editor. |
| `choose {prompt, options, min, max, as}` | Select distinct IDs from explicit `{id, label, condition?}` options. Returns a bounded string array; labels never determine availability. |
| `selectTargets {prompt, from, includeSelf, min, max, filter?, as}` | Select a bounded actor array from `connectedParty` or `allActors` (including offline saved actors). Optional `filter` sees `candidate`; `includeSelf` is explicit. |
| `let {value, as}` | Bind a typed value at this step, including snapshots needed before later spending/changing a pool. |
| `branch {condition, then, else?}` | Execute exactly one ordered branch; omitted `else` is empty. Both branches are validated. |
| `forEach {collection, item, maxIterations, steps}` | Iterate a finite typed collection. If its size exceeds the declared cap, fail rather than truncate. There is no `while`, recursive call or unbounded repeat. |
| `call` / `handler` | Invoke the validated template/signature above. `as` is invalid when no output is declared. |
| `applyEffect {effect, target?, as?}` / `removeEffect {key, target?}` | Apply/remove typed effects subject to core ownership/protection. An effect is `{key, name, kind, duration, stacking, text?, bindings?, automation?}`. `kind` is `buff`/`debuff`; `duration` uses the existing manual/rest/scene/session meanings. `stacking` is `stack`, `replaceSource`, or actor-wide `replaceKey`. Keys and display names are separate. |
| `createEntity {kind, name, stats, as}` / `setMode {group, mode, effect}` | Describe a source-owned entity with numeric stats, or replace that source's active mode in a group. No entity/mode persistence or UI is introduced by these shapes. |
| `report {text, values?}` | Format explicit scalar substitutions using the existing brace escaping. Missing substitutions fail; report text never executes mechanics. |

`resource` references are `{track: "hp"|"stress"|"hope"|"armor"}`, `{resource: "<local ID>"}`,
or an expression returning a typed resource handle. Actor targets are expressions returning actor handles.
Primitive calculations use the staged local state in order, except the documented pre-payment roll
snapshot. Cancellation or rejection must not leak staged costs, uses, inventory or effects; this is a
requirement on tasks C/G, **not** a claim that an atomic executor exists here.

### Expression grammar, values and bounds

A literal string is always data. An expression is exactly `{expr: "<expression>"}`.
The parser produces an AST and checks types/references; it does not evaluate expressions.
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

- `actor`: `id`, `name`, `level`, `tier`; `base.{proficiency,spellcast,traits.<Trait>}` versus
  derived `stats.{proficiency,spellcast,evasion,armorScore,majorThreshold,severeThreshold,traits.<Trait>}`;
  `tracks.{hp,stress,armor}.{marked,max,available}` and `tracks.hope.{current,max}`.
- `source.{id,name,category}`, `gm.fear`, declared `resources.<id>` (or `resources["hyphenated-id"]`),
  `params.<name>`, earlier `results.<name>`, and current `locals.<name>`.
- Roll triggers provide `event.roll.{kind,tags,weapon,magic}`. After-roll contexts and `roll` outputs
  also expose `total`, `hasDuality`, `hope`, `fear`, `critical`, `outcome`, `successKnown`, `success`,
  `difficulty`, and bounded `dice[] {face,sides,kept,source,pool}`. Unknown success is not failure:
  use `successKnown` to distinguish it. Unavailable difficulty is represented by `successKnown: false`,
  `difficulty: 0`, `success: false`. Non-Duality results additionally have `hasDuality: false`,
  zero Hope/Fear, `critical: false` and `outcome: ""`; these are explicit tagged-record values, not
  invented Duality dice.
- `rest.completed` provides `event.rest.kind`; damage events provide
  `event.damage.{amount,severity,markedHp,type}`. `candidate` exists only in target filters,
  and `die` only in dice-edit predicates/value expressions. Unavailable contexts are validation errors.

Functions are `min`/`max` (2-16 numbers), `floor`/`ceil`/`abs` (one number), `clamp` (three numbers),
`count(array)`, `contains(array, element)`, `hasFeature(name)`, `hasEffect(key)`, `loadoutCount(domain)`
and `cardCount(domain)`. Feature/effect tests are explicit data references, never prose inference or
feature-name switches. Domain counts are case-insensitive: loadout-only (including the source when
applicable) versus loadout plus vault. `track("...")` and `resource("...")` require known literal keys
and return handles; the latter requires a declaration in the current source.

Structural and execution bounds are enforced by the shared JSON Schema and the v2 parser/validator
in `web/src/automation-v2/`. The exported workflow ceilings are `MAX_EXPANDED_STEPS` and
`MAX_WORKFLOW_DEPTH` in `validate.ts`; other parser, JSON-size, collection and field bounds are
implemented alongside their validation logic. Boundary tests are the executable source for exact
numeric ceilings. When changing a bound, update its enforcing code/schema and tests together, then
update this reference if the supported input contract changes. Runtime handlers must enforce the same
execution ceilings; static validation cannot evaluate parameter-dependent values.

### v1 conversion subset and parity fixtures

Conversion is conservative, deterministic and non-mutating. It changes the envelope version and the
explicit automation sources only; it never wraps an opaque v1 object in a nominal v2 rule/handler.
Fixtures in `src\test\resources\daggerheart\automation-v2` pair reviewed v1/v2 documents for class
features, conditional passives/options/reactions, resource costs, limits, effects/consumables and
nested grimoire spells. A native v2 workflow fixture exercises template and typed-handler reuse with
different names/parameters. TypeScript tests also exercise all nine categories and malformed input.

Supported automation fields are `resources` (`id`, `label`, `initial`, optional `max`), `uses`,
`modifiers`, `actions`, `rollOptions`, `rollTriggers`, their corresponding `conditional*` arrays,
`manual`, and `texts`. Ordinary action resource steps and simple modifier effects, literal single-pool
dice, explicit costs and common feature/effect/resource/loadout gates convert. Details:

- `@level`, `@tier`, base/derived trait/Spellcast/Proficiency values, Hope, GM Fear, Armor values,
  domain-card counts and unambiguous declared custom resources become explicit typed expressions.
  Base `@proficiency`/`@spellcast`/`@Trait` must not become their derived `@total_*` counterparts.
  Report-specific current-trait semantics, rounding/clamps and the nonempty-Armor condition are retained.
- Resources remain uncapped when no maximum exists; v1 initialization clamps explicitly when a cap
  exists. No recharge is invented. Cross-source references, duplicate global pool declarations inside
  the input catalog, or case-ambiguous pools fail rather than becoming unrelated local counters.
  Cross-catalog bindings are not resolved by this single-document converter; callers must establish
  self-contained sources before adopting converted catalogs.
- `uses` becomes a declared `source` counter. An action/option/trigger's own `uses` overrides that
  source limit with an independent counter, as in the current interpreter; `usesSource: false`
  bypasses only the source counter. IDs use `action-`, `option-`, `trigger-` prefixes; passive IDs use
  their original array/index. This supplies deterministic definitions, not saved-counter migration.
- Roll option contributions precede payment. Level dice select the highest matching threshold, with
  an explicit fallback; only options support current v1 `@tier`/`@fear` dice counts. Weapon-owned
  scopes, required/default selections and after-roll audiences remain explicit.
- `when: "failure"` stays table-confirmed, not a newly invented known-failure test.
  `successIfKnown`, `failedOnly`, critical/ordinary Hope distinctions and explicit known-success
  requirements remain separate conditions. Outcome conversion never grants Hope automatically.
- Action dice amounts become named `roll` outputs used by subsequent changes. Reports reading a
  custom resource snapshot it before costs; other report amounts are bound after costs but before
  steps. Effect keys retain v1's actor-wide replace-by-name semantics using `replaceKey`.
  Consumable actions consume one unit unless `keepItem`; options consume only when explicitly
  configured, never just because the source is a consumable.

Unsupported fields/combinations fail at their original field path, including stateful recharge/group
rules, cross-source/tag identity resolution, preparation/consumption workflows, creation/progression,
attachments, specialized features/handlers and complex action-roll/damage/rest workflows. Numeric
strings or old formulas are accepted only where their v1 meaning is known. Ambiguous mixed modifier
targets, inert/conflicting fields and duplicate IDs are errors. Expanding the converter requires a
lossless fixture; do not approximate behavior to make the maintained catalogs pass.

Run the focused foundation checks with `npm test -- automation-v2` in `web`.
Build/resource validation follows the browser contract in [`ARCHITECTURE.md`](ARCHITECTURE.md#browser-resources-and-validation).
