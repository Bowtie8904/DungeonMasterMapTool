// Automation v2 workflow runtime (backlog task C). Contract: docs/AUTOMATION_V2_SCHEMA.md, "Runtime".
// Executes statically validated rules against a staged copy of the workflow state. Nothing is written to
// the caller's state: a completed run returns the staged state and an operation log for the owner to commit.

import { randomId } from '../random-id';
import { isLocalId, MAX_ENTITY_STATS, MAX_STATE_ITEMS, MAX_STATE_SOURCES, MAX_STATE_STRING, type EntityState,
  type SourceKind, type SourceState, type StateValue } from '../daggerheart/automation-state';
import { formatText, pluralName, templatePlaceholders, trackNoun, type TextVars } from '../daggerheart/texts';
import { sharedPlural, sharedText } from '../daggerheart/text-catalog';
import { ABSENT, ActorRef, adapt, checkRollContext, checkRollData, describe, dieRecord, EffectRef, effectTags, EntityRef, isRecord,
  evaluateToJson, evaluateValue, EvaluationError, MAX_RUNTIME_ITEMS, NO_ROLL_IDENTITY, record, ResourceHandle, RollRef, rollContextRecord,
  Optional, optionalGold, optionalTrack, toJson, type ActorSnapshot, type CharacterQueries, type EvalEnv, type JsonValue, type RollContextData,
  type RollDie, type RuntimeRecord, type RuntimeValue } from './evaluate';
import { CURRENT_TRACKS, REFRESH_PERIODS, TRAITS, UNSPENDABLE_TRACKS, type Automation, type Dice, type Effect, type FormStep, type NumberValue, type Reset, type ResourceRef, type Rule, type Signature, type SpentUse, type StateType, type Step, type Template, type Track,
  Trigger, Value, ValueType } from './schema';
import { CLAIM_STEPS, eventScope, isPassiveRollModifier, isClaimSourceTarget, isLiteralTrackChange, restRule, MAX_EXPANDED_STEPS, BORROW_CONTEXT, MAX_WORKFLOW_DEPTH, SUMMON_CONTEXT, SUMMON_REQUESTED_ROLL,
  TRANSFORM_CONTEXT } from './validate';
import { composeForm, transformedLine, type TransformChoice, type TransformRequest } from './transform';
import { ruleText, stepText } from './required-texts';

/** Largest die count and die size a runtime roll accepts. */
export const MAX_DICE = 1000;
export const MAX_SIDES = 1000;
const STAT_KEY = /^[A-Za-z_][A-Za-z0-9_]{0,127}$/;
const MAX_ENTITY_NAME = 240;

/** A source instance whose v2 automation runs. `key` is its `automationState` record key. */
export interface RuntimeSource {
  key: string;
  kind: SourceKind;
  /** Catalog entry ID when known, otherwise the display name. */
  id: string;
  name: string;
  category: string;
  automation: Automation;
  /** Effect automation receives its evaluated `bindings` here as `params`. */
  params?: Readonly<Record<string, RuntimeValue>>;
  /** Items and consumables; required by `consumeItem`. */
  inventory?: boolean;
  /**
   * The Copycat borrowed-card namespace of a borrowed card and its spells (its legacy `Copycat/<card>/` prefix);
   * absent for every other source. Pools the borrowed card or its spells share are kept under that prefix, as v1
   * prefixed only the resources the borrowed card itself declares; every other pool is the character's.
   */
  poolScope?: string;
  /**
   * The source is on the sheet but not active (a vault card, carried gear, an item without quantity): its shared
   * resources define no pool, as v1's `resourceDefinitions` reads only active sources.
   */
  inactive?: boolean;
  /** An active source's position in v1's resource order (see `activeAutomations` in dispatch.ts); absent, list order. */
  poolOrder?: number;
  /** The source's legacy usage key (`feat:<name>`, `card:<name>`...), which a `counterMax` step names (task G3h). */
  legacyKey?: string;
  /** Task Z4: the name of the feature the source's row shows (armor and weapons), which code-owned report lines use. */
  label?: string;
  /**
   * Task Z1: the character that applied an effect instance (its `sourceActorId`). Its `bindPool {actor: "source"}` bindings
   * resolve to the host-kept mirror of that character's pool (`sourcePoolKey`); without it they bind the holder's own pool.
   */
  applier?: string;
}

/**
 * Task Z1: the key of the holder's mirror of pool `pool` of the character `actor` (a `bindPool {actor: "source"}` binding) in the
 * character-level resources map. The host keeps it equal to that character's pool and applies the holder's spends of it there.
 */
export const sourcePoolKey = (actor: string, pool: string): string => `source:${actor}:${pool}`;
/** Task Z1: whether a resources-map key is a mirror of another character's pool (see `sourcePoolKey`). */
export const isSourcePoolKey = (key: string): boolean => key.startsWith('source:');

/** Task Z1: the label of a mirrored pool: the `label` of a binding of the sources that resolves to `key`, else its pool ID. */
export function sourcePoolLabel(sources: Iterable<RuntimeSource>, key: string): string {
  for (const source of sources) {
    if (source.applier === undefined) continue;
    for (const binding of poolDeclarations(source.automation).bound)
      // Task TX3b: a binding of another character's pool names it with its required label.
      if (binding.actor === 'source' && sourcePoolKey(source.applier, binding.pool) === key) return binding.label!;
  }
  return key.slice(key.lastIndexOf(':') + 1);
}

/**
 * Task G3h: the `counterMax` steps of a v2 automation, directly in its unconditional passive rules (a host-read marker, so the
 * host's `SourceAutomation.V2.counterMaxima` reads the same steps).
 */
export function counterMaxima(automation: Automation): Extract<Step, { type: 'counterMax' }>[] {
  // Also read from unvalidated sheet copies (v1 `usesMax`), so malformed rules are skipped, not trusted.
  const rules: unknown = automation.rules;
  return (Array.isArray(rules) ? rules as Rule[] : [])
    .filter(rule => rule?.trigger?.type === 'passive' && rule.condition === undefined && Array.isArray(rule.steps))
    .flatMap(rule => rule.steps.filter((step): step is Extract<Step, { type: 'counterMax' }> => step?.type === 'counterMax'
      && typeof step.source === 'string' && typeof step.counter === 'string' && Number.isSafeInteger(step.max)));
}

/**
 * Task G3h: the most uses an active source raises the counter `counter` of `source` to (0 when none does): the `counterMax`
 * steps of the context's active v2 sources that name the source's usage key, and for its `source` counter (v1 `uses`) the v1
 * `usesOverrides` of the sheet's active v1 sources (`legacyUsesOverrides`), so a mixed v1/v2 sheet keeps the override.
 */
export function counterOverride(ctx: Pick<RuntimeContext, 'sources' | 'legacyUsesOverrides'>, source: RuntimeSource, counter: string): number {
  if (!source.legacyKey) return 0;
  let max = 0;
  for (const other of Object.values(ctx.sources ?? {})) {
    if (other.inactive) continue;
    for (const step of counterMaxima(other.automation))
      if (step.source === source.legacyKey && step.counter === counter) max = Math.max(max, step.max);
  }
  if (counter === 'source') max = Math.max(max, ctx.legacyUsesOverrides?.[source.legacyKey] ?? 0);
  return max;
}

/** Task J0: the `entityPool` declarations of a v2 automation, directly in its unconditional passive rules. */
export function entityPoolSteps(automation: Automation): Extract<Step, { type: 'entityPool' }>[] {
  return automation.rules.filter(rule => rule.trigger.type === 'passive' && rule.condition === undefined)
    .flatMap(rule => rule.steps.filter((step): step is Extract<Step, { type: 'entityPool' }> => step.type === 'entityPool'));
}

/**
 * Task J0: why `additions` (entities per pool ID) cannot be summoned, in v1 `summonProblem`'s words, or null when they can.
 * Empty selections are not a problem (the summon itself requires at least one entity).
 */
export function summonProblem(request: Pick<SummonRequest, 'pools' | 'perAction' | 'total' | 'room'>,
  additions: Readonly<Record<string, number>>): string | null {
  let sum = 0;
  for (const [id, n] of Object.entries(additions)) {
    if (n === 0) continue;
    const pool = request.pools.find(item => item.id === id);
    if (!pool) return 'That circle is not unlocked.';
    if (!Number.isInteger(n) || n < 0) return 'Enter whole numbers of Entities.';
    if (n > pool.space) return sharedText('blocked.summon.poolSpace', { label: pool.label, amount: pool.space, name: pool.space === 1 ? pool.name : pluralName(pool.name) });
    sum += n;
  }
  if (sum > request.perAction) return sharedPlural('blocked.summon.perAction', request.perAction, { amount: request.perAction });
  if (request.room !== null && request.total !== null && sum > request.room)
    return sharedPlural('blocked.summon.total', request.total, { amount: request.total, room: request.room });
  return null;
}

/** The pools a source shares (its `resource {pool}` declarations) and binds (`bindPool`), in declaration order. */
export function poolDeclarations(automation: Automation): { shared: { id: string; pool: string }[];
  bound: { id: string; pool: string; access: 'read' | 'write'; actor?: 'source'; label?: string }[] } {
  const declared = declarationsOf(automation);
  return {
    shared: [...declared.resources.entries()].flatMap(([id, declaration]) => declaration.step.pool === undefined ? []
      : [{ id, pool: declaration.step.pool }]),
    bound: [...declared.bindings.entries()].map(([id, { step }]) => ({ id, pool: step.pool, access: step.access,
      ...step.actor && { actor: step.actor }, ...step.label !== undefined && { label: step.label } })),
  };
}

/** The source and local resource ID that define a shared pool (its label, initial value and maximum). */
export interface PoolDefinition { source: RuntimeSource; resource: string }

/**
 * Where `pool`, as seen from `from`, is stored: the key of the sheet's character-level pool map (the legacy `resources`
 * map v1 also reads), and the active source that defines it, if any. The key is the borrowed-card prefix plus the pool
 * when `from` belongs to a borrowed card whose card or spells share that pool, else the pool ID itself. Several
 * active sources may share one pool; they share one value, and the last of them in sheet order defines it, as v1's
 * `resourceDefinitions` keeps the last definition of an ID.
 */
export function resolvePool(sources: Iterable<RuntimeSource>, from: RuntimeSource, pool: string): { key: string; definition?: PoolDefinition } {
  // Task Z1: an effect's binding of its applier's pool reads the host-kept mirror, which no source of the holder defines.
  if (from.applier !== undefined && poolDeclarations(from.automation).bound.some(item => item.pool === pool && item.actor === 'source'))
    return { key: sourcePoolKey(from.applier, pool) };
  const list = [...sources];
  const scope = from.poolScope ?? '';
  const sharedInScope = (source: RuntimeSource) => (source.poolScope ?? '') === scope
    && poolDeclarations(source.automation).shared.some(item => item.pool === pool);
  const key = scope && (sharedInScope(from) || list.some(sharedInScope)) ? `${scope}${pool}` : pool;
  const definition = poolDefinitionByKey(list, key);
  return { key, ...definition && { definition } };
}

/** The active source that defines the pool stored under `key` (the last in v1's resource order), if any. */
export function poolDefinitionByKey(sources: Iterable<RuntimeSource>, key: string): PoolDefinition | undefined {
  const pool = key.slice(key.lastIndexOf('/') + 1);
  let definition: PoolDefinition | undefined;
  let rank = -Infinity;
  let index = 0;
  for (const source of sources) {
    const position = source.poolOrder ?? index++;
    if (source.inactive || `${source.poolScope ?? ''}${pool}` !== key) continue;
    const shared = poolDeclarations(source.automation).shared.find(item => item.pool === pool);
    if (shared && position >= rank) { definition = { source, resource: shared.id }; rank = position; }
  }
  return definition;
}

/** The failure for a pool that no active source defines. */
export function poolUnavailable(pool: string): EvaluationError {
  return new EvaluationError('reference', `Resource unavailable: no active v2 source shares the pool "${pool}"`);
}

/** Everything a workflow may read or stage. The runtime never mutates the caller's copy. */
export interface WorkflowState {
  actors: Record<string, ActorSnapshot>;
  fear: { value: number; max: number };
  /** The acting character's `automationState.sources`. */
  sources: Record<string, SourceState>;
  /** Inventory quantities by source key. */
  quantities: Record<string, number>;
  /**
   * Shared pool values by pool key (see `resolvePool`): the sheet's character-level `resources` map, which v1 also
   * reads and writes. Absent keys hold the defining source's initial value. A completed run's staged `pools` must be
   * written back to that map.
   */
  pools?: Record<string, number>;
}

export const CANCELLED: unique symbol = Symbol('automation-v2.cancelled');
type Answer<T> = T | typeof CANCELLED | Promise<T | typeof CANCELLED>;

export interface ChoiceRequest { prompt: string; options: { id: string; label: string }[]; min: number; max: number; binding?: string }
export interface TargetRequest { prompt: string; candidates: { id: string; name: string }[]; min: number; max: number }
export interface EntityRequest { prompt: string; candidates: { id: string; kind: string; name: string }[]; min: number; max: number }
/**
 * A dice picker (task I4b, `selectDice`): the selectable dice of a roll, each with its position in the roll's `dice` (`index`), its
 * size, face, whether it counts toward the total (`kept`) and the breakdown entry it belongs to (`source`). Answered with indexes.
 */
export interface DiceRequest { prompt: string; dice: { index: number; sides: number; face: number; kept: boolean; source: string }[];
  min: number; max: number }
/**
 * Task J0: one entity pool a summon may add to: its key (`<source key>/<resource>`), the entity name, the pool's label, the
 * entities it holds and how many more its own maximum leaves room for (its group's limit is the request's `total`/`room`).
 */
export interface SummonPool { id: string; name: string; label: string; held: number; space: number }
/**
 * Task J0: how many entities to add to each pool (`summonEntities`): at most `perAction` in all and, when the pools share a group
 * limit, `room` more of `total` (`held` are held now). Infinite limits are `null`. Answered with a count per pool ID.
 */
export interface SummonRequest { prompt: string; pools: SummonPool[]; perAction: number; total: number | null; held: number; room: number | null }
/** Task J3: a domain card of another active character's loadout of printed level 1 to `maxLevel`, to borrow (`borrowCard`). */
export interface BorrowRequest { prompt: string; maxLevel: number }
/** The lending character's ID and name and the card's name and printed level, as the host lists them. */
export interface BorrowChoice { actor: string; from: string; name: string; level: number }
export interface AmountRequest { prompt: string; min: number; max: number; binding?: string;
  /** Label of the dialog's confirming button; the default is "Continue". */
  submit?: string;
  /** The step's `as`: the name its answer is bound to, also for a non-inline request. */
  as?: string }
/** A plain roll the roll owner posts to the chat, rolled by the host: `count` dice of `sides` (kept highest `keep`) after an optional named base. */
export interface ChatRollRequest { label: string; count: number; sides?: number; keep?: number;
  base?: { label: string; value: number }; origin: { source: string; rule?: string };
  /** A damage roll of this type, with a flat `bonus` after the dice, paid for by `spent` (named in the roll's breakdown). */
  damage?: 'magic' | 'physical'; bonus?: number; spent?: string;
  /** Task TX0b: the singular of `spent`, named when exactly one die was paid for. */
  spentOne?: string;
  /** Shown on the posted roll's card; `{result}` becomes its total. */
  consequence?: string;
  /** The v1 action ID the roll is also tagged with (`featureAction:<source key>:<action>`). */
  action?: string }
/**
 * A damage roll the roll owner makes in its damage dialog: `dice` as written, scaled and typed like the source's own damage action,
 * or (`weapon`) the damage of the named weapon of the roll an after-roll rule reacts to, whose Fear die is `attackFear`.
 */
export interface DamageRequest { dice?: { count: number; sides: number; bonus?: number }; damageType?: 'physical' | 'magic'; fixed?: boolean;
  extraDice?: number; spellcastCount?: boolean; origin: { source: string; rule?: string };
  critical?: boolean; spell?: boolean; weapon?: string; halfProficiency?: boolean; attackFear?: number;
  /** Set by the roll owner, never by a rule: the chat recipient of the attack whose weapon damage this is (whispered stays private). */
  recipient?: string }
export interface RollRequest { trait?: string; attack: boolean; reaction: boolean; difficulty?: number;
  origin?: { source: string; rule?: string; action?: string };
  /** The ID of the source's action rule whose `requestDamage` is the roll's weapon (task G2c). */
  weapon?: string;
  /** With `weapon`: the key of the effect the requesting rule applies, whose own rule `weapon` is (task G2e). */
  weaponEffect?: string;
  /** Task Z4: numbers the posted roll carries by name (`requestRoll.record`), as `v2record:<name>:<n>` source tags. */
  record?: Readonly<Record<string, number>> }

/**
 * Runs made inside a roll that a workflow requests (the roll options selected in its roll or damage dialog). They start from
 * the workflow's staged state and join it, so the workflow and its options commit as one batch. Valid only until the
 * interaction answers.
 */
export interface NestedRuns {
  /** A copy of the workflow's staged state, including runs joined so far. */
  state(): WorkflowState;
  /**
   * Joins completed runs that started from `state()`: `state` becomes the workflow's staged state and `operations` (their
   * state changes, in run order) follow the workflow's operations so far. Throws once the interaction has answered.
   */
  join(state: WorkflowState, operations: readonly Operation[]): void;
  /**
   * A copy of the workflow's operation log so far (joined runs included), in order. With `state()` it is the run's staged
   * prefix, which the roll owner commits before it posts the roll (see the schema reference, "commit prefix").
   */
  operations(): Operation[];
  /** True until the interaction answers; afterwards runs can no longer join. */
  pending(): boolean;
}

/** UI/host providers. A missing provider fails the step that needs it; `CANCELLED` cancels the whole run. */
export interface Interactions {
  choose?(request: ChoiceRequest): Answer<readonly string[]>;
  selectTargets?(request: TargetRequest): Answer<readonly string[]>;
  selectEntities?(request: EntityRequest): Answer<readonly string[]>;
  /** Task I4b: the indexes of the dice the player picked. */
  selectDice?(request: DiceRequest): Answer<readonly number[]>;
  requestAmount?(request: AmountRequest): Answer<number>;
  /** Task J0: how many entities to add to each pool (`summonEntities`), by pool ID; pools left out add none. */
  summonEntities?(request: SummonRequest): Answer<Readonly<Record<string, number>>>;
  /** Task J3: the card the player borrows (`borrowCard`). */
  borrowCard?(request: BorrowRequest): Answer<BorrowChoice>;
  /** Task J1: the form a `transform` step applies (v1's Beastform dialog). */
  transform?(request: TransformRequest): Answer<TransformChoice>;
  /** Returns the completed roll as documented roll data (validated before use). Options run inside the roll join through `nested`. */
  requestRoll?(request: RollRequest, nested?: NestedRuns): Answer<unknown>;
  /** Posts a plain roll to the chat. Resolves true once it was sent; the host rolls it, so the run never learns the result. */
  requestChatRoll?(request: ChatRollRequest): Answer<boolean>;
  /**
   * Opens the roll owner's damage dialog for a damage roll of the source and resolves true once the roll was sent. The owner
   * rolls and posts it, so the run never learns the result; closing the dialog unsent cancels the run. Options run inside the
   * dialog join through `nested`.
   */
  requestDamage?(request: DamageRequest, nested?: NestedRuns): Answer<boolean>;
}

/** Another character of the party. It can be targeted only when the caller also supplies its snapshot in `state.actors`. */
export interface PartyMember { id: string; name: string; connected: boolean }

export interface HandlerApi {
  readonly actor: string;
  readonly source: { key: string; id: string; name: string; category: string };
  /** Appends a JSON operation to the run's operation log. */
  emit(operation: { [key: string]: JsonValue }): void;
  /** Charges work against the shared expanded-step budget; fails when exhausted. */
  consume(steps: number): void;
}

/** Code registered by the application; catalogs only reference it by ID through a matching signature. */
export interface RegisteredHandler {
  signature: Signature;
  run(args: Readonly<Record<string, RuntimeValue>>, api: HandlerApi): RuntimeValue | undefined | Promise<RuntimeValue | undefined>;
}

export interface RuntimeContext {
  /** The acting actor; must be present in `state.actors`. */
  actor: string;
  /** The character whose sheet this is, when the caller knows its ID (display only: a held effect applied by this character binds its own pool). */
  ownActor?: string;
  /**
   * Task I6: `ancestry` is the sheet's ancestry text (a mixed "A / B"; default: the ancestries joined so) and `ancestryFeature` the
   * one ancestry feature the character keeps (absent while it keeps all of them).
   */
  character: { class: string; subclass: string; ancestries: string[]; community: string; ancestry?: string; ancestryFeature?: string };
  /** Sheet queries of the acting actor; `hasEffect` is answered from the staged actor effects. */
  queries: Omit<CharacterQueries, 'hasEffect'>;
  state: WorkflowState;
  /** Optional pre-payment snapshot for the current before-roll modifier, while spends still use staged state. */
  rollSnapshot?: WorkflowState;
  /** Other v2 sources by key, needed to read resources through explicit cross-source handles. */
  sources?: Readonly<Record<string, RuntimeSource>>;
  /**
   * The v1-defined custom resources of the sheet (v1 `resourceDefinitions`, task N2), which share the character's resources
   * map with v2 pools: each key once, with its group, evaluated `groupMax` and v1 resource-order rank (source position *
   * MAX_STATE_ITEMS + declaration index). Group rooms and re-clamping count them as v1 does.
   */
  legacyResources?: readonly LegacyResource[];
  /**
   * Task G3h: the v1 `usesOverrides` of the sheet's active v1 sources, the highest per usage key, which raise a v2 source's
   * `source` counter as v1's `usesMax` raises a v1 source's uses (`counterOverride`).
   */
  legacyUsesOverrides?: Readonly<Record<string, number>>;
  templates?: readonly Template[];
  handlers?: Readonly<Record<string, RegisteredHandler>>;
  interactions?: Interactions;
  /**
   * The party: whether each member's player is connected, for `selectTargets from: "connectedParty"`. Only members with a
   * snapshot in `state.actors` are offered; members known by identity alone are hidden until host-linked actor data exists (K).
   */
  party?: readonly PartyMember[];
  /**
   * Task F4: the name of the acting character's active generated weapon, when a generated weapon is its only active weapon. The
   * `steps` of a `generatedWeapon` step of that name apply only then.
   */
  generatedWeapon?: string;
  rollAvailability?(request: RollRequest): string | undefined;
  /**
   * Task RD4: why the core death-move dialog cannot be opened for `move` now (v1 `actionBlocker`'s death-move checks), read as the
   * availability of a death-move action (`deathMove {move}`) before its uses.
   */
  deathMoveAvailability?(move: string): string | undefined;
  /**
   * The `option:` roll tag the roll owner writes for a before-roll option of `source` (its `presentation.optionId`), which
   * `optionTag("<id>")` reads (task G2e); undefined where the owner writes none. Without it, `optionTag` fails the run.
   */
  optionTag?(source: RuntimeSource, optionId: string): string | undefined;
  /**
   * Task J1: the forms of a family that the served class catalog declares (a `transform` with `catalog`, v1 `assumeBeastform`, which
   * reads the Druid class catalog). Without it such a step fails.
   */
  catalogForms?(group: string): readonly FormStep[] | Promise<readonly FormStep[]>;
  /** Returns an integer in 1..sides. Defaults to a uniform cryptographic die. */
  rollDie?(sides: number): number;
  /** Returns a new effect ID (1-300 characters). Defaults to a random UUID. */
  createId?(): string;
}

/**
 * Task Z4: the report line of a literal track change of an `armor.cleared` rule (`isLiteralTrackChange`), naming the source's
 * label: v1's Overflowing line "<feature>: gained <n> Hope.". Task TX2c: texts.json `report.literal.*`, shared with the host
 * (ArmorFeatureRules.literalTrackLine).
 */
export function literalTrackLine(label: string, step: Extract<Step, { type: 'change' }>, amount: number): string {
  const name = (step.resource as { track: string }).track;
  if (step.operation === 'set') return sharedText('report.literal.set', { label, resource: trackNoun(name, step.amount as number), amount: step.amount as number });
  return sharedText(`report.literal.${step.operation === 'gain' ? 'gain' : step.operation === 'mark' ? 'mark' : 'clear'}`,
    { label, amount, resource: trackNoun(name, amount) });
}

/** Task I6: the character's ancestry text (`character.ancestry`). */
export const characterAncestry = (c: RuntimeContext['character']): string => c.ancestry ?? c.ancestries.join(' / ');

/** A v1-defined custom resource (see `RuntimeContext.legacyResources`). */
export interface LegacyResource { key: string; group?: string; groupMax?: number; max?: number; rank: number }

export interface RuntimeDiagnostic {
  /** JSON Pointer into the source automation, or into `/templates/<id>` for template steps. */
  path: string;
  code: string;
  message: string;
  source?: string;
  /** Template call chain, outermost first. */
  calls?: string[];
  /** Task TX2a: the amount an `unpayable` spend could not pay (structured; `message` is display text only). */
  amount?: number;
}

export type Operation = { type: string } & { [key: string]: JsonValue };

/**
 * Task J0: a part of a completed run that ran as another source (the `entities.summoned` rules a summon runs for the sources whose
 * entity pools it added to): its source, the operations it covers (`operations`, consecutive, in order) and the staged state after
 * them. A commit splits the run at these parts, so each part is checked as its own source's run (see `commitRun`).
 */
export interface RunSegment { source: string; operations: number; state: WorkflowState }

export type RuntimeResult =
  | { status: 'completed'; state: WorkflowState; operations: Operation[]; reports: string[]; results: Record<string, JsonValue>;
      /** Task J0: the run's parts by source, in order, when a part ran as another source; absent otherwise. */
      segments?: RunSegment[];
      /** Task K9: the rule's expression-valued `invite.maxClaims`, evaluated when the run completed. */
      inviteMaxClaims?: number }
  | { status: 'skipped'; reason: string }
  | { status: 'cancelled'; path: string }
  | { status: 'failed'; diagnostics: RuntimeDiagnostic[] };

/** Event data for a run: `{roll}` for roll triggers, the documented event fields for event triggers. */
export type RuntimeEvent = { [key: string]: unknown };

class RuntimeFailure extends Error {
  constructor(readonly path: string, readonly code: string, readonly detail: string, readonly calls: readonly string[],
    readonly amount?: number) {
    super(`${path}: ${detail}`);
  }
}

class Cancelled extends Error {
  constructor(readonly path: string) { super(`Cancelled at ${path}`); }
}

interface Declaration<T extends Step['type']> { step: Extract<Step, { type: T }>; path: string }
interface Declared {
  resources: Map<string, Declaration<'resource'>>;
  /** Pool bindings by local resource ID. */
  bindings: Map<string, Declaration<'bindPool'>>;
  counters: Map<string, Declaration<'counter'>>;
  states: Map<string, Declaration<'state'>>;
  entities: Set<string>;
  modes: Set<string>;
}

const declaredCache = new WeakMap<Automation, Declared>();

function nestedSteps(step: Step): Step[][] {
  switch (step.type) {
    case 'branch': return [step.then, step.else ?? []];
    case 'forEach': return [step.steps];
    case 'table': return step.outcomes.map(outcome => outcome.steps ?? []);
    default: return [];
  }
}

/** Task J1: the `form` or `formWaiver` declarations of an automation (top-level steps of its unconditional passive rules). */
export function formSteps<T extends 'form' | 'formWaiver'>(automation: Automation, type: T): Extract<Step, { type: T }>[] {
  return automation.rules.filter(rule => rule.trigger.type === 'passive' && rule.condition === undefined)
    .flatMap(rule => rule.steps.filter((step): step is Extract<Step, { type: T }> => step.type === type));
}

/** Declarations of one automation block: top-level steps of passive rules plus entity kinds and mode groups. */
function declarationsOf(automation: Automation): Declared {
  const cached = declaredCache.get(automation);
  if (cached) return cached;
  const declared: Declared = { resources: new Map(), bindings: new Map(), counters: new Map(), states: new Map(), entities: new Set(), modes: new Set() };
  const walk = (steps: Step[]) => steps.forEach(step => {
    if (step.type === 'createEntity') declared.entities.add(step.kind);
    if (step.type === 'setMode') declared.modes.add(step.group);
    nestedSteps(step).forEach(walk);
  });
  automation.rules.forEach((rule, i) => {
    if (rule.trigger.type === 'passive' && rule.condition === undefined)
      rule.steps.forEach((step, j) => {
        const path = `/rules/${i}/steps/${j}`;
        if (step.type === 'resource') declared.resources.set(step.id, { step, path });
        else if (step.type === 'bindPool') declared.bindings.set(step.id, { step, path });
        else if (step.type === 'counter') declared.counters.set(step.id, { step, path });
        else if (step.type === 'state') declared.states.set(step.id, { step, path });
      });
    walk(rule.steps);
  });
  declaredCache.set(automation, declared);
  return declared;
}

interface Frame {
  source: RuntimeSource;
  rule?: string;
  /** Inside a template: the rule that called it, which names a transform or summon prompt (operation origins keep `rule` unset). */
  caller?: string;
  /** Undefined inside templates, which see no source declarations. */
  declared?: Declared;
  template?: string;
  params: Readonly<Record<string, RuntimeValue>>;
  results: Map<string, RuntimeValue>;
  locals: Map<string, RuntimeValue>;
  event?: RuntimeValue;
  trigger?: Trigger;
  depth: number;
  calls: readonly string[];
  extra?: Readonly<Record<string, RuntimeValue>>;
  /**
   * Task TX4: the bindings (`as`) of `change` steps on another character's track, by the index of the operation each emitted. A
   * report step that states such a binding names it on its operation (`changes`), so the host can restate the line with the amount
   * the live sheet applied.
   */
  changeOps?: Map<string, number>;
}

function child(frame: Frame, extra?: Record<string, RuntimeValue>): Frame {
  return { ...frame, results: new Map(frame.results), locals: new Map(frame.locals), depth: frame.depth + 1,
    extra: extra ? { ...frame.extra, ...extra } : frame.extra };
}

function mapRecord(map: ReadonlyMap<string, RuntimeValue>): RuntimeRecord {
  return record(Object.fromEntries(map));
}

/** A record whose fields are computed on access, so reading one resource never evaluates unrelated ones. */
function lazyRecord(keys: Iterable<string>, get: (key: string) => RuntimeValue): RuntimeRecord {
  const out = Object.create(null) as Record<string, RuntimeValue>;
  for (const key of keys) Object.defineProperty(out, key, { enumerable: true, get: () => get(key) });
  return Object.freeze(out);
}

function freezeState(value: StateValue): RuntimeValue {
  return Array.isArray(value) ? Object.freeze([...value]) : value as RuntimeValue;
}

function storable(type: StateType): ValueType {
  return typeof type === 'object' && 'array' in type ? { array: type.array, maxItems: type.maxItems } : type;
}

/** Uniform integer in 1..sides from the platform CSPRNG (rejection sampling, no modulo bias). */
export function cryptoDie(sides: number): number {
  const limit = Math.floor(0x100000000 / sides) * sides;
  const buffer = new Uint32Array(1);
  for (;;) {
    globalThis.crypto.getRandomValues(buffer);
    if (buffer[0] < limit) return (buffer[0] % sides) + 1;
  }
}

const PASSIVE_ONLY = new Set<string>(['resource', 'bindPool', 'counter', 'state', 'modify', 'experienceRefund', 'damageRules', 'weaponProfile',
  'generatedWeapon', 'weaponRestriction', 'reloading', 'attach', 'restConfig', 'deathMove', 'tokenLight', 'tokenMovement', 'counterMax',
  'entityPool', 'helpDie', 'helpExperiences', 'helpEvasion', 'form', 'formWaiver']);
const PASSIVE_STEPS = new Set<string>([...PASSIVE_ONLY, 'grant', 'let', 'branch', 'forEach', 'call']);
const BEFORE_ROLL_DICE = new Set<string>(['advantage', 'disadvantage', 'ignoreDisadvantage', 'advantageDie',
  'disadvantageDie', 'replaceDie', 'extraDie', 'helperDie']);

/** Runtime mirror of the validator's step-context rules, for defense against unvalidated input. */
function contextProblem(step: Step, trigger: Trigger | undefined, inventory: boolean): string | undefined {
  if (step.type === 'consumeItem' && !inventory) return 'consumeItem requires an inventory source, not a feature or effect';
  if (!trigger) return undefined;
  // Task G3b2: the claimant runs a claim rule of another character's source; it changes only the claimant's tracks and effects.
  if (trigger.type === 'claim') {
    if (!CLAIM_STEPS.has(step.type)) return `${step.type} cannot run in a claim rule`;
    if ((step.type === 'spend' || step.type === 'change') && !(typeof step.resource === 'object' && 'track' in step.resource))
      return 'A claim rule changes only the claimant\'s core tracks';
    // Task G3c: a `change` of a core track may name the inviting character (`event.claim.source`).
    if (step.type === 'change' && step.target !== undefined && !isClaimSourceTarget(step))
      return 'A claim rule changes only the claimant or the inviting character';
    if ((step.type === 'applyEffect' || step.type === 'removeEffect') && step.target !== undefined)
      return 'A claim rule changes only the claimant';
  }
  const passive = trigger.type === 'passive';
  // Task RD1: a rest choice and a downtime action declare how they change the rest with `restConfig`, which a run skips.
  // Task RD4: a death-move action (`move`) is a step of an action rule.
  if (PASSIVE_ONLY.has(step.type) && !passive && !(step.type === 'restConfig' && restRule(trigger))
    && !(step.type === 'deathMove' && step.move !== undefined)) return `${step.type} requires a passive rule`;
  if (passive && !PASSIVE_STEPS.has(step.type)) return `${step.type} cannot run in a passive rule`;
  if (step.type === 'grant' && (step.lifetime === 'source') !== passive)
    return 'Source-lifetime grants require a passive rule; permanent grants require an event or action';
  const roll = trigger.type === 'roll' ? trigger.phase : undefined;
  if (step.type === 'rollModifier' && !roll) return 'rollModifier requires a roll trigger';
  if ((step.type === 'choose' || step.type === 'requestAmount') && step.inline && roll !== 'before')
    return 'Inline controls require a before-roll trigger';
  if (step.type === 'requestChatRoll' && roll === 'before') return 'requestChatRoll cannot run in a before-roll rule';
  if (step.type === 'requestDamage' && roll === 'before') return 'requestDamage cannot run in a before-roll rule';
  if (step.type === 'requestRoll' && trigger.type !== 'action') return 'requestRoll can only run in an action rule';
  if (step.type === 'summonEntities' && trigger.type !== 'action') return SUMMON_CONTEXT;
  if (step.type === 'borrowCard' && trigger.type !== 'action') return BORROW_CONTEXT;
  if (step.type === 'helpAlly' && trigger.type !== 'action') return 'helpAlly requires an action rule';
  if (step.type === 'transform' && trigger.type !== 'action') return TRANSFORM_CONTEXT;
  if (step.type === 'outgoingDamage' && roll !== 'before') return 'outgoingDamage requires a before-roll trigger';
  if (step.type === 'experienceCost' && roll !== 'before') return 'Experience cost replacement requires a before-roll trigger';
  if (step.type === 'rollOutcome' && roll !== 'after') return 'rollOutcome requires an after-roll trigger';
  if (step.type === 'rollDifficulty' && roll !== 'before') return 'rollDifficulty requires a before-roll trigger';
  if (step.type === 'rollTrait' && roll !== 'before') return 'rollTrait requires a before-roll trigger';
  // `extraDie` runs in both phases: a die of `size` before a roll, the host's extra Hope or Fear die after it (task G2e).
  if (step.type === 'dualityDice' && (!roll || step.operation !== 'extraDie' && BEFORE_ROLL_DICE.has(step.operation) !== (roll === 'before')))
    return `${step.operation} is not available ${roll ? `${roll} a roll` : 'outside a roll trigger'}`;
  if ((step.type === 'adjustDamage' || step.type === 'damageGate' || step.type === 'damageDice')
      && (trigger.type !== 'event' || trigger.event !== 'damage.before'))
    return `${step.type} requires the damage.before event`;
  return undefined;
}

class Execution {
  readonly staged: WorkflowState;
  private evaluationState?: WorkflowState;
  readonly operations: Operation[] = [];
  readonly reports: string[] = [];
  /** Task K8: effects this run applied; a replaceSourceEverywhere replacement removes only effects held before the run. */
  private readonly appliedEffects = new Set<string>();
  /** Task J0: finished parts of the run that ran as another source (see `RunSegment`), and where the current part starts. */
  readonly segments: RunSegment[] = [];
  private segment?: { source: string; start: number };
  /** A roll was requested in this run; a summon cannot then split it into parts (and the other way round). */
  private requestedRoll = false;
  private executed = 0;
  private rolls = 0;
  private readonly templates = new Map<string, Template>();
  private readonly computing = new Set<string>();
  /** Handles created through read-only pool bindings; writing through one fails. */
  private readonly readOnly = new WeakSet<ResourceHandle>();
  /** Effects held by entities during this run, keyed by `entity:<source>/<id>`. */
  private readonly entityEffects = new Map<string, { id: string; key: string; source: string }[]>();

  /** `copy: false` reads the caller's state directly; only for read-only passive evaluation. */
  constructor(readonly ctx: RuntimeContext, copy = true) {
    this.staged = copy ? structuredClone(ctx.state) : ctx.state;
    for (const template of ctx.templates ?? []) {
      if (this.templates.has(template.id))
        throw new RuntimeFailure(`/templates/${template.id}`, 'duplicate', `Duplicate template "${template.id}"`, []);
      this.templates.set(template.id, template);
    }
    if (!Object.hasOwn(this.staged.actors, ctx.actor))
      throw new RuntimeFailure('', 'reference', `The acting actor "${ctx.actor}" is not in the workflow state`, []);
  }

  frame(source: RuntimeSource, trigger?: Trigger, event?: RuntimeValue): Frame {
    return { source, declared: declarationsOf(source.automation), params: source.params ?? {}, results: new Map(),
      locals: new Map(), event, trigger, depth: 1, calls: [] };
  }

  // ---- evaluation ----

  env(frame: Frame): EvalEnv {
    const actor = (id: string): ActorSnapshot => {
      const state = this.evaluationState ?? this.staged;
      if (!Object.hasOwn(state.actors, id)) throw new EvaluationError('reference', `Actor "${id}" is not available`);
      return state.actors[id];
    };
    return {
      root: name => this.root(frame, name),
      actor,
      entity: ref => this.entity(ref),
      queries: { ...this.ctx.queries, hasEffect: (key, includeProtected = true) => actor(this.ctx.actor).effects.some(effect => effect.key === key && (includeProtected || !effect.protected)),
        // Task I7: answered from the staged actor effects too, so an effect applied earlier in the run counts.
        // The snapshot carries `effectTags` of each held instance (the committed sheet's derivation, dispatch.ts); an effect
        // applied in the run carries its definition's tags, which `effectTags` keeps as they are.
        hasEffectTag: tag => actor(this.ctx.actor).effects.some(effect => effectTags({ tags: effect.tags, key: effect.key }).includes(tag)),
        // Task K9: a held v2 effect's state as the run has staged it; otherwise (a v1 effect) the sheet's query.
        // An effect applied earlier in the run is read from its applyEffect operation. As the host (SheetQueries.effectStateOf):
        // the staged value, else the literal initial of an unconditional passive number state declaration.
        effectState: (key, state) => {
          const held = actor(this.ctx.actor).effects.find(effect => effect.key === key);
          if (!held) return undefined;
          const applied = this.operations.find(op => op.type === 'applyEffect' && op.holder === this.ctx.actor && op.id === held.id) as
            { effect?: { automation?: Automation } } | undefined;
          const automation = applied ? applied.effect?.automation : this.ctx.sources?.[`effect:${held.id}`]?.automation;
          if (!applied && !this.ctx.sources?.[`effect:${held.id}`]) return this.ctx.queries.effectState?.(key, state);
          const stored = (this.evaluationState ?? this.staged).sources[`effect:${held.id}`]?.state?.[state];
          if (typeof stored === 'number' && Number.isFinite(stored)) return stored;
          for (const rule of automation?.rules ?? []) {
            if (rule.trigger.type !== 'passive' || rule.condition !== undefined) continue;
            for (const step of rule.steps)
              if (step.type === 'state' && step.id === state && step.valueType === 'number')
                return typeof step.initial === 'number' && Number.isFinite(step.initial) ? step.initial : undefined;
          }
          return undefined;
        },
        // Task L3: answered from the staged actor effects too, so an effect applied earlier in the run is read with its bindings.
        effectParam: (key, name) => {
          const params = actor(this.ctx.actor).effects.find(effect => effect.key === key)?.params;
          return params && Object.hasOwn(params, name) ? params[name] : undefined;
        } },
      track: (name: Track) => new ResourceHandle(this.ctx.actor, { track: name }),
      resource: id => {
        const binding = frame.declared?.bindings.get(id);
        if (binding) {
          const handle = new ResourceHandle(this.ctx.actor, { pool: this.poolKey(frame.source, binding.step.pool) });
          if (binding.step.access === 'read') this.readOnly.add(handle);
          return handle;
        }
        const declaration = frame.declared?.resources.get(id);
        if (!declaration)
          throw new EvaluationError('reference', `Undeclared source resource "${id}"; pass a resource handle explicitly`);
        if (declaration.step.pool !== undefined)
          return new ResourceHandle(this.ctx.actor, { pool: this.poolKey(frame.source, declaration.step.pool) });
        return new ResourceHandle(this.ctx.actor, { source: frame.source.key, resource: id });
      },
      optionTag: optionId => this.ctx.optionTag?.(frame.source, optionId),
    };
  }

  private root(frame: Frame, name: string): RuntimeValue | undefined {
    if (frame.extra && Object.hasOwn(frame.extra, name)) return frame.extra[name];
    const declared = frame.declared;
    const state = this.evaluationState ?? this.staged;
    const sourceState = state.sources[frame.source.key];
    switch (name) {
      case 'actor': return new ActorRef(this.ctx.actor);
      case 'source': return record({ id: frame.source.id, name: frame.source.name, category: frame.source.category });
      case 'gm': return record({ fear: state.fear.value });
      case 'character': {
        const c = this.ctx.character;
        return record({ class: c.class, subclass: c.subclass, ancestries: Object.freeze([...c.ancestries]), community: c.community,
          ancestry: characterAncestry(c), ancestryFeature: c.ancestryFeature === undefined ? ABSENT : new Optional(true, c.ancestryFeature) });
      }
      case 'params': return record({ ...frame.params });
      case 'results': return mapRecord(frame.results);
      case 'locals': return mapRecord(frame.locals);
      case 'event': return frame.event;
      case 'resources': return lazyRecord([...declared?.resources.keys() ?? [], ...declared?.bindings.keys() ?? []], id => {
        const binding = declared?.bindings.get(id);
        return binding ? this.poolValue(frame.source, binding.step.pool) : this.resourceValue(frame.source, id);
      });
      case 'state': return lazyRecord(declared?.states.keys() ?? [], id => this.stateValue(frame.source, id));
      case 'entities':
        return record(Object.fromEntries([...declared?.entities ?? []].map(kind => [kind, Object.freeze((sourceState?.entities ?? [])
          .filter(entity => entity.kind === kind).map(entity => new EntityRef(frame.source.key, entity.id)))])));
      case 'modes':
        return record(Object.fromEntries([...declared?.modes ?? []].map(group => [group, sourceState?.modes?.[group]?.mode ?? ''])));
      default: return undefined;
    }
  }

  entity(ref: EntityRef): EntityState {
    const found = (this.evaluationState ?? this.staged).sources[ref.source]?.entities?.find(entity => entity.id === ref.id);
    if (!found) throw new EvaluationError('reference', `Entity "${ref.id}" no longer exists`);
    return found;
  }

  fail(frame: Frame, path: string, code: string, message: string): never {
    throw new RuntimeFailure(path, code, message, frame.calls);
  }

  /** Runs `work`, attributing evaluation errors to `path`. */
  at<T>(frame: Frame, path: string, work: () => T): T {
    try { return work(); }
    catch (error) {
      if (error instanceof EvaluationError) this.fail(frame, path, error.code, error.message);
      throw error;
    }
  }

  value(frame: Frame, value: Value, path: string, expected?: ValueType): RuntimeValue {
    return this.at(frame, path, () => {
      const result = evaluateValue(value, this.env(frame), expected);
      return expected ? adapt(result, expected, 'Value') : result;
    });
  }

  number(frame: Frame, value: NumberValue, path: string): number {
    return this.value(frame, value, path, 'number') as number;
  }

  boolean(frame: Frame, value: Value, path: string): boolean {
    return this.value(frame, value, path, 'boolean') as boolean;
  }

  /** A whole number in `min..max`. */
  integer(frame: Frame, value: NumberValue, path: string, min: number, max = Number.MAX_SAFE_INTEGER): number {
    const result = this.number(frame, value, path);
    if (!Number.isInteger(result) || result < min || result > max)
      this.fail(frame, path, 'range', `Expected a whole number from ${min}${max === Number.MAX_SAFE_INTEGER ? ' up' : ` to ${max}`}, got ${result}`);
    return result;
  }

  // ---- source state ----

  /**
   * The sources pools resolve against: the context's sources, plus the running source when the caller did not list it
   * (a workflow's own source is always one of its candidates).
   */
  private poolSources(from?: RuntimeSource): RuntimeSource[] {
    const sources = Object.values(this.ctx.sources ?? {});
    return from && !sources.some(source => source.key === from.key) ? [...sources, from] : sources;
  }

  /** Where `pool` is stored and which active source defines it, seen from `from` (see `resolvePool`). */
  resolve(from: RuntimeSource, pool: string): { key: string; definition?: PoolDefinition } {
    return resolvePool(this.poolSources(from), from, pool);
  }

  poolKey(from: RuntimeSource, pool: string): string {
    return this.resolve(from, pool).key;
  }

  /** The shared pool's value: the stored value, else the defining source's initial value. */
  poolValue(from: RuntimeSource, pool: string): number {
    const { key, definition } = this.resolve(from, pool);
    const stored = (this.evaluationState ?? this.staged).pools?.[key];
    if (stored !== undefined) return stored;
    // Task Z1: a mirror the host has not written (yet) holds nothing.
    if (isSourcePoolKey(key)) return 0;
    if (!definition) throw poolUnavailable(pool);
    return this.initialValue(definition.source, definition.resource);
  }

  /**
   * The value and capacity of the pool stored under `key`; changing a pool requires an active defining source. The
   * capacity is its maximum, lowered by the room its `group` has left (task N2, see `groupRoom`).
   */
  private poolByKey(key: string, from?: RuntimeSource): { current: number; max?: number } {
    // Task Z1: the holder spends another character's pool through its mirror, which can only fall (its maximum is its value).
    if (isSourcePoolKey(key)) {
      const current = (this.evaluationState ?? this.staged).pools?.[key] ?? 0;
      return { current, max: current };
    }
    const definition = poolDefinitionByKey(this.poolSources(from), key);
    if (!definition) throw poolUnavailable(key.slice(key.lastIndexOf('/') + 1));
    const stored = (this.evaluationState ?? this.staged).pools?.[key];
    return { current: stored ?? this.initialValue(definition.source, definition.resource),
      max: this.capacity(definition.source, definition.resource, key, from) };
  }

  /**
   * The highest value a resource may hold (v1 `resourceGroupRoom`): its own maximum and, when it declares `group` and
   * `groupMax`, the group maximum minus what the other members hold. A shared pool's group members are the other pools
   * that active sources define with the same group (character-level, as v1's one resources map); a local resource's are
   * the same source's other local resources of that group. Undefined means uncapped.
   */
  private capacity(source: RuntimeSource, id: string, key?: string, from?: RuntimeSource): number | undefined {
    const own = this.resourceMax(source, id);
    const declaration = declarationsOf(source.automation).resources.get(id)!;
    const { group, groupMax } = declaration.step;
    if (group === undefined || groupMax === undefined) return own;
    const cap = this.groupMax(source, id);
    let others = 0;
    if (key !== undefined) {
      // v1 resourceGroupRoom: every other member of the group in the character's one resources map, each key once (a pool
      // shared by several sources, or also defined by a v1 source, is one member), by its stored value (absent is 0).
      const pools = (this.evaluationState ?? this.staged).pools ?? {};
      for (const [other, member] of groupMembers(this.poolSources(from), this.ctx.legacyResources))
        if (other !== key && member.group === group) others += pools[other] ?? 0;
    } else {
      for (const [other, entry] of declarationsOf(source.automation).resources)
        if (other !== id && entry.step.pool === undefined && entry.step.group === group) others += this.resourceValue(source, other);
    }
    const room = Math.max(0, cap - others);
    return own === undefined ? room : Math.min(own, room);
  }

  /** `capacity` of a declared resource as its source sees it: a shared pool by its key, a local resource in its source. */
  roomOf(source: RuntimeSource, id: string): number | undefined {
    const step = declarationsOf(source.automation).resources.get(id)?.step;
    if (!step) throw new EvaluationError('reference', `Source "${source.name}" declares no resource "${id}"`);
    if (step.pool === undefined) return this.capacity(source, id);
    return this.poolByKey(resolvePool(this.poolSources(source), source, step.pool).key, source).max;
  }

  sourceOf(frame: Frame, key: string, path: string): RuntimeSource {
    if (key === frame.source.key) return frame.source;
    const source = this.ctx.sources?.[key];
    return source ?? this.fail(frame, path, 'reference', `Source "${key}" is not available to this workflow`);
  }

  private sourceRecord(source: RuntimeSource, frame: Frame, path: string): SourceState {
    let state = this.staged.sources[source.key];
    if (!state) {
      if (Object.keys(this.staged.sources).length >= MAX_STATE_SOURCES)
        this.fail(frame, path, 'limit', `A sheet holds at most ${MAX_STATE_SOURCES} source records`);
      state = { source: { kind: source.kind, name: source.name.slice(0, MAX_STATE_STRING) } };
      this.staged.sources[source.key] = state;
    } else if (state.legacy)
      this.fail(frame, path, 'state', `Source "${source.name}" has a legacy state mirror; v2 state cannot be written to it`);
    return state;
  }

  /** Writes one map slot, enforcing the persisted-state item bound. */
  writeSlot<K extends 'resources' | 'counters' | 'state' | 'modes'>(source: RuntimeSource, frame: Frame, path: string,
    section: K, id: string, value: NonNullable<SourceState[K]>[string]): void {
    const state = this.sourceRecord(source, frame, path);
    const map = (state[section] ?? {}) as Record<string, unknown>;
    if (!Object.hasOwn(map, id) && Object.keys(map).length >= MAX_STATE_ITEMS)
      this.fail(frame, path, 'limit', `A source holds at most ${MAX_STATE_ITEMS} ${section} entries`);
    map[id] = value;
    (state as unknown as Record<string, unknown>)[section] = map;
  }

  private sourceFrame(source: RuntimeSource): Frame {
    return this.frame(source);
  }

  private guarded<T>(key: string, frame: Frame, path: string, work: () => T): T {
    if (this.computing.has(key)) this.fail(frame, path, 'cycle', `Resource "${key}" depends on itself`);
    this.computing.add(key);
    try { return work(); } finally { this.computing.delete(key); }
  }

  /** Current maximum of a declared resource; undefined means uncapped. */
  resourceMax(source: RuntimeSource, id: string): number | undefined {
    const declaration = declarationsOf(source.automation).resources.get(id);
    if (!declaration) throw new EvaluationError('reference', `Source "${source.name}" declares no resource "${id}"`);
    const { step } = declaration;
    if (step.max === undefined) return undefined;
    const frame = this.sourceFrame(source);
    const path = `${declaration.path}/max`;
    return this.guarded(`${source.key}/${id}/max`, frame, path, () => {
      const max = this.number(frame, step.max!, path);
      if (max < 0) this.fail(frame, path, 'range', `Resource "${id}" has a negative maximum ${max}`);
      return max;
    });
  }

  /** The evaluated `groupMax` of a declared resource that has one. */
  groupMax(source: RuntimeSource, id: string): number {
    const declaration = declarationsOf(source.automation).resources.get(id);
    if (declaration?.step.groupMax === undefined) throw new EvaluationError('reference', `Resource "${id}" declares no group maximum`);
    const frame = this.sourceFrame(source);
    const path = `${declaration.path}/groupMax`;
    const groupMax = declaration.step.groupMax;
    return this.guarded(`${source.key}/${id}/groupMax`, frame, path, () => this.number(frame, groupMax, path));
  }

  resourceValue(source: RuntimeSource, id: string): number {
    const declaration = declarationsOf(source.automation).resources.get(id);
    if (!declaration) throw new EvaluationError('reference', `Source "${source.name}" declares no resource "${id}"`);
    if (declaration.step.pool !== undefined) return this.poolValue(source, declaration.step.pool);
    const stored = (this.evaluationState ?? this.staged).sources[source.key]?.resources?.[id];
    if (stored !== undefined) return stored;
    return this.initialValue(source, id);
  }

  /** A declared resource's initial value, clamped to its maximum. */
  initialValue(source: RuntimeSource, id: string): number {
    const initial = this.unclampedInitial(source, id);
    const max = this.resourceMax(source, id);
    return max === undefined ? initial : Math.min(initial, max);
  }

  /** A declared resource's initial value, at least 0, not yet clamped to its maximum (v1 `applyRest` writes it so). */
  unclampedInitial(source: RuntimeSource, id: string): number {
    const declaration = declarationsOf(source.automation).resources.get(id);
    if (!declaration) throw new EvaluationError('reference', `Source "${source.name}" declares no resource "${id}"`);
    const frame = { ...this.sourceFrame(source), declared: { ...declarationsOf(source.automation), resources: new Map() } };
    const path = `${declaration.path}/initial`;
    return this.guarded(`${source.key}/${id}`, frame, path, () => Math.max(0, this.number(frame, declaration.step.initial, path)));
  }

  /** A number field (`loss`, `reset/to`) of a declared resource, evaluated in its source like its initial value. */
  resourceNumber(source: RuntimeSource, id: string, field: string, value: NumberValue): number {
    const declaration = declarationsOf(source.automation).resources.get(id);
    if (!declaration) throw new EvaluationError('reference', `Source "${source.name}" declares no resource "${id}"`);
    const frame = this.sourceFrame(source);
    const path = `${declaration.path}/${field}`;
    return this.guarded(`${source.key}/${id}/${field}`, frame, path, () => this.number(frame, value, path));
  }

  stateValue(source: RuntimeSource, id: string): RuntimeValue {
    const declaration = declarationsOf(source.automation).states.get(id);
    if (!declaration) throw new EvaluationError('reference', `Source "${source.name}" declares no state "${id}"`);
    const stored = (this.evaluationState ?? this.staged).sources[source.key]?.state?.[id];
    const type = storable(declaration.step.valueType);
    // An optional state (task N2) reads as an optional value: absent while it holds none and declares no initial value.
    const optional = declaration.step.optional === true;
    if (stored !== undefined) {
      const value = adapt(freezeState(stored), type, `Saved state "${id}"`);
      return optional ? new Optional(true, value) : value;
    }
    if (declaration.step.initial === undefined) return ABSENT;
    const frame = { ...this.sourceFrame(source), declared: { ...declarationsOf(source.automation), states: new Map() } };
    const initial = this.value(frame, declaration.step.initial, `${declaration.path}/initial`, type);
    return optional ? new Optional(true, initial) : initial;
  }

  // ---- execution ----

  charge(frame: Frame, path: string, steps: number): void {
    if (!Number.isInteger(steps) || steps < 0) this.fail(frame, path, 'handler', `Invalid step charge ${steps}`);
    this.executed += steps;
    if (this.executed > MAX_EXPANDED_STEPS)
      this.fail(frame, path, 'limit', `Workflow executed more than ${MAX_EXPANDED_STEPS} steps`);
  }

  async steps(frame: Frame, steps: readonly Step[], path: string): Promise<void> {
    if (frame.depth > MAX_WORKFLOW_DEPTH) this.fail(frame, path, 'limit', `Workflow depth exceeds ${MAX_WORKFLOW_DEPTH}`);
    if (!Array.isArray(steps)) this.fail(frame, path, 'value', 'Expected an ordered list of steps');
    for (const [i, step] of steps.entries()) await this.step(frame, step, `${path}/${i}`);
  }

  private bind(frame: Frame, step: Step, path: string, output: RuntimeValue | undefined): void {
    const name = 'as' in step ? step.as : undefined;
    if (name === undefined) return;
    if (output === undefined) this.fail(frame, `${path}/as`, 'output', `${step.type} does not return a value`);
    if (frame.results.has(name)) this.fail(frame, `${path}/as`, 'duplicate', `Binding "results.${name}" already exists`);
    frame.results.set(name, output);
    const changes = frame.changeOps ??= new Map();
    if (step.type === 'change' && this.foreignChange === this.operations.length - 1) changes.set(name, this.foreignChange);
    else changes.delete(name);
  }

  /** Task TX4: the index of the last emitted `change` of another character's track (see `Frame.changeOps`). */
  private foreignChange = -1;

  emit(operation: Operation): void {
    this.operations.push(operation);
  }

  private async step(frame: Frame, step: Step, path: string): Promise<void> {
    this.charge(frame, path, 1);
    if (typeof step !== 'object' || step === null || typeof step.type !== 'string')
      this.fail(frame, path, 'value', 'Expected a step object with a type');
    const problem = contextProblem(step, frame.trigger, frame.source.inventory === true);
    if (problem) this.fail(frame, path, 'context', problem);
    const output = await this.perform(frame, step, path);
    this.bind(frame, step, path, output);
  }

  private async perform(frame: Frame, step: Step, path: string): Promise<RuntimeValue | undefined> {
    switch (step.type) {
      case 'resource': case 'bindPool': case 'counter': case 'state':
        if (frame.template || frame.depth !== 1)
          this.fail(frame, path, 'declaration', 'Declarations belong directly in an unconditional passive rule');
        return undefined;
      // Task RD1: read by the rest resolution without running the rule.
      case 'restConfig':
        if (frame.trigger?.type !== 'event' && frame.trigger?.type !== 'action') return this.declarative(frame, step, path);
        return undefined;
      case 'setState': return this.setState(frame, step, path);
      case 'spend': return this.spend(frame, step, path);
      case 'change': return this.change(frame, step, path);
      case 'changeFear': return this.changeFear(frame, step, path);
      case 'use': return this.use(frame, step, path);
      case 'consumeItem': return this.consumeItem(frame, step, path);
      case 'roll': {
        const roll = this.rollDice(frame, step.dice, `${path}/dice`, 'plain', 'dice');
        this.emit({ type: 'roll', ...step.label !== undefined && { label: step.label }, roll: toJson(roll) });
        return roll;
      }
      case 'damageDice': {
        // Task L2a: read by the code-owned damage resolution as a declaration; a run rolls it like a plain roll.
        const roll = this.rollDice(frame, step.dice, `${path}/dice`, 'plain', 'dice');
        this.emit({ type: 'damageDice', source: frame.source.key, ...step.success !== undefined && { success: step.success },
          ...step.each !== undefined && { each: step.each }, roll: toJson(roll) } as unknown as Operation);
        return roll;
      }
      case 'chatRoll': {
        const roll = this.rollDice(frame, step.dice, `${path}/dice`, 'plain', 'dice');
        this.emit({ type: 'chatRoll', label: step.label, roll: toJson(roll) });
        return roll.data.total;
      }
      case 'table': return this.table(frame, step, path);
      case 'damageRoll': {
        const proficiency = step.proficiency ? this.actorSnapshot(frame, this.ctx.actor, path).stats.proficiency : 1;
        const roll = this.rollDice(frame, step.dice, `${path}/dice`, 'damage', 'damage', proficiency);
        this.emit({ type: 'damageRoll', ...step.damageType !== undefined && { damageType: step.damageType }, roll: toJson(roll) });
        return roll;
      }
      case 'editDice': return this.editDice(frame, step, path);
      case 'repostRoll': return this.repostRoll(frame, step, path);
      case 'requestRoll': return this.requestRoll(frame, step, path);
      case 'requestChatRoll': return this.requestChatRoll(frame, step, path);
      case 'require':
        if (!this.boolean(frame, step.when, `${path}/when`))
          this.fail(frame, path, 'unavailable', formatText(step.unavailable, { source: frame.source.name }));
        return undefined;
      case 'requestDamage': return this.requestDamage(frame, step, path);
      case 'requestAmount': return this.requestAmount(frame, step, path);
      case 'choose': return this.choose(frame, step, path);
      case 'selectTargets': return this.selectTargets(frame, step, path);
      case 'selectEntities': return this.selectEntities(frame, step, path);
      case 'selectDice': return this.selectDice(frame, step, path);
      case 'let': return this.value(frame, step.value, `${path}/value`);
      case 'branch': {
        const condition = this.boolean(frame, step.condition, `${path}/condition`);
        if (condition) await this.steps(child(frame), step.then, `${path}/then`);
        else if (step.else) await this.steps(child(frame), step.else, `${path}/else`);
        return undefined;
      }
      case 'forEach': return this.forEach(frame, step, path);
      case 'call': return this.call(frame, step, path);
      case 'handler': return this.handler(frame, step, path);
      case 'applyEffect': return this.applyEffect(frame, step, path);
      case 'removeEffect': return this.removeEffect(frame, step, path);
      case 'createEntity': return this.createEntity(frame, step, path);
      case 'updateEntity': return this.updateEntity(frame, step, path);
      case 'removeEntity': return this.removeEntity(frame, step, path);
      case 'summonEntities': return this.summonEntities(frame, step, path);
      case 'transform': return this.transform(frame, step, path);
      case 'setMode': return this.setMode(frame, step, path);
      case 'clearMode': return this.clearMode(frame, step, path);
      case 'report': return this.report(frame, step, path);
      case 'startCountdown': return this.startCountdown(frame, step, path);
      case 'borrowCard': return this.borrowCard(frame, step, path);
      case 'moveCard': return this.moveCard(frame, step, path);
      case 'replaceAncestry': return this.replaceAncestry(frame, step, path);
      case 'refreshUses': return this.refreshUses(frame, step);
      case 'restoreUse': return this.restoreUse(frame, step, path);
      case 'rerollRestDie': return this.rerollRestDie(frame, path);
      // Task K1: the help the host gives an ally; the sheet's Help an Ally dialog names the ally in the commit (`ally`).
      case 'helpAlly':
        if (frame.depth !== 1) this.fail(frame, path, 'context', 'helpAlly must be directly in an action rule');
        this.emit({ type: 'helpAlly', source: frame.source.key, die: step.die, ...step.spellcastOnly && { spellcastOnly: true } });
        return undefined;
      // Task RD4: a death-move action's button opens the core death-move dialog (the sheet routes it there); it never runs.
      case 'deathMove':
        if (step.move !== undefined) this.fail(frame, path, 'interaction', 'Use the Death move dialog to resolve this feature and its costs.');
        return this.declarative(frame, step, path);
      default: return this.declarative(frame, step, path);
    }
  }

  /** Steps whose effect is owned by the roll, damage, rest or passive pipeline: emitted with evaluated values. */
  private declarative(frame: Frame, step: Step, path: string): undefined {
    const dice = (value: Dice, at: string) => ({ count: this.integer(frame, value.count, `${at}/count`, 0, MAX_DICE),
      sides: this.integer(frame, value.sides, `${at}/sides`, 1, MAX_SIDES),
      ...value.bonus !== undefined && { bonus: this.number(frame, value.bonus, `${at}/bonus`) } });
    const number = (field: string, value: NumberValue | undefined) =>
      value === undefined ? {} : { [field]: this.number(frame, value, `${path}/${field}`) };
    const source = frame.source.key;
    switch (step.type) {
      case 'modify': this.emit({ type: 'modify', source, stat: step.stat, value: this.number(frame, step.value, `${path}/value`) }); break;
      case 'grant': {
        // Task I5: a recorded permanent grant names the permanent effect of the actor that records its reversal.
        let record: EffectRef | undefined;
        if (step.record !== undefined) {
          const value = this.value(frame, step.record, `${path}/record`);
          if (!(value instanceof EffectRef) || value.holder !== this.ctx.actor)
            this.fail(frame, `${path}/record`, 'value', 'A permanent grant is recorded on an effect of the acting character');
          record = value;
        }
        const amount = record ? this.integer(frame, step.amount, `${path}/amount`, 1, 100) : this.number(frame, step.amount, `${path}/amount`);
        this.emit({ type: 'grant', source, stat: step.stat, lifetime: step.lifetime, amount,
          ...record && { holder: record.holder, effect: record.id } });
        break;
      }
      case 'experienceCost':
        if (frame.depth !== 1 || step.resource !== 'stress' || !Number.isFinite(step.multiplier)
            || this.operations.some(operation => operation.type === 'experienceCost'))
          this.fail(frame, path, 'value', 'One Experience replacement needs Stress and a finite multiplier');
        this.emit({ type: 'experienceCost', source, resource: step.resource, multiplier: step.multiplier });
        break;
      case 'outgoingDamage':
        if (frame.depth !== 1 || this.operations.some(operation => operation.type === 'outgoingDamage' && operation.source === source))
          this.fail(frame, path, 'value', 'One outgoingDamage step is allowed directly in a before-roll rule');
        {
          const { linkedDamage, rerollBelow, ...settings } = step;
          this.emit({ ...structuredClone(settings) as unknown as Operation, source,
            ...linkedDamage !== undefined && { linkedDamage: this.number(frame, linkedDamage, `${path}/linkedDamage`) },
            // Task I4b: the damage dice below this value are rerolled once by the host (`damageRules.rerollBelow`).
            ...rerollBelow !== undefined && { rerollBelow: this.integer(frame, rerollBelow, `${path}/rerollBelow`, 0, MAX_SIDES) } });
        }
        break;
      case 'experienceRefund': {
        const pool = dice(step.dice, `${path}/dice`);
        const match = typeof step.diceText === 'string' && /^(\d*)d(\d+)([+-]\d+)?$/i.exec(step.diceText.trim());
        if (frame.depth !== 1 || !match || Number(match[1] || 1) !== pool.count || Number(match[2]) !== pool.sides
            || Number(match[3] ?? 0) !== (pool.bonus ?? 0) || !Number.isFinite(step.min))
          this.fail(frame, path, 'value', 'Experience refund dice and label must describe the same literal pool');
        this.emit({ type: 'experienceRefund', source, dice: pool, diceText: step.diceText, min: step.min });
        break;
      }
      case 'rollModifier': {
        this.evaluationState = frame.trigger?.type === 'roll' && frame.trigger.phase === 'before' ? this.ctx.rollSnapshot : undefined;
        try {
          this.emit({ type: 'rollModifier', source, ...number('value', step.value),
            // Task M3b: subtracted dice (a penalty die) stay marked, so the roll owner writes them as a negative dice term.
            ...step.dice && { dice: { ...dice(step.dice, `${path}/dice`), ...step.dice.subtract && { subtract: true } } },
            // Task I4b: the roll owner marks the contribution's dice as dice of this pool.
            ...step.diceResource !== undefined && { diceResource: step.diceResource } });
        } finally { this.evaluationState = undefined; }
        break;
      }
      case 'rollOutcome': this.emit({ type: 'rollOutcome', source, outcome: step.outcome }); break;
      case 'rollTrait': {
        const trait = this.value(frame, step.trait, `${path}/trait`);
        if (typeof trait !== 'string' || !(TRAITS as readonly string[]).includes(trait))
          this.fail(frame, `${path}/trait`, 'value', 'rollTrait must evaluate to a trait name');
        this.emit({ type: 'rollTrait', source, trait });
        break;
      }
      case 'rollDifficulty': this.emit({ type: 'rollDifficulty', source, value: this.number(frame, step.value, `${path}/value`) }); break;
      case 'dualityDice': {
        // After a roll, swap/bonus/reroll change the posted Duality dice, which the host applies; a roll without Duality dice fails here.
        if (frame.trigger?.type === 'roll' && frame.trigger.phase === 'after' && step.operation !== 'repeat' && !this.eventRoll(frame)?.data.hasDuality)
          this.fail(frame, path, 'dice', `${step.operation} changes the Duality dice, and this roll has none`);
        if (step.operation === 'repeat' && step.die === 'duality' && frame.trigger?.type === 'roll' && !this.eventRoll(frame)?.data.hasDuality)
          this.fail(frame, path, 'dice', 'Only a Duality roll can be repeated');
        const value = step.value === undefined ? undefined : this.number(frame, step.value, `${path}/value`);
        if (step.operation === 'bonus' && frame.trigger?.type === 'roll' && frame.trigger.phase === 'after'
            && (!Number.isInteger(value) || value! < 1 || value! > 100))
          this.fail(frame, `${path}/value`, 'range', 'A Duality die bonus after the roll must be a whole number from 1 to 100');
        this.emit({ ...structuredClone(step) as unknown as Operation, source, ...value !== undefined && { value } });
        break;
      }
      case 'adjustDamage': this.emit({ type: 'adjustDamage', source, operation: step.operation, ...number('amount', step.amount),
        ...step.resource !== undefined && { resource: toJson(this.handle(frame, step.resource, `${path}/resource`)) } }); break;
      case 'damageGate': this.emit({ ...structuredClone(step) as unknown as Operation, source }); break;
      case 'damageRules': this.emit({ ...structuredClone(step) as unknown as Operation, source,
        ...number('extraDice', step.extraDice), ...number('dropLowest', step.dropLowest) }); break;
      case 'weaponProfile': this.emit({ ...structuredClone(step) as unknown as Operation, source, damage: dice(step.damage, `${path}/damage`) }); break;
      case 'generatedWeapon': {
        const { steps, ...weapon } = step;
        this.emit({ ...structuredClone(weapon) as unknown as Operation, source });
        // Its own modifiers apply while it is the character's active weapon (task F4).
        if (steps && this.ctx.generatedWeapon === step.name)
          for (const [i, modify] of steps.entries()) {
            if (modify.type !== 'modify') this.fail(frame, `${path}/steps/${i}`, 'context', 'A generated weapon applies only modify steps');
            this.declarative(frame, modify, `${path}/steps/${i}`);
          }
        break;
      }
      case 'rollReward': this.emit({ type: 'rollReward', source, ...step.hope !== undefined && { hope: step.hope },
        ...step.stress !== undefined && { stress: step.stress }, ...step.instead && { instead: true } }); break;
      case 'reloading': this.emit({ ...structuredClone(step) as unknown as Operation, source, dice: dice(step.dice, `${path}/dice`) }); break;
      case 'weaponRestriction': case 'attach': case 'restConfig': case 'deathMove': case 'tokenLight': case 'tokenMovement': case 'counterMax':
      case 'entityPool': case 'helpDie': case 'helpExperiences': case 'helpEvasion':
        this.emit({ ...structuredClone(step) as unknown as Operation, source }); break;
      // Task J1: read by `transform` steps from the declaring source, never folded.
      case 'form': this.emit({ type: 'form', source, group: step.group, name: step.name }); break;
      case 'formWaiver': this.emit({ type: 'formWaiver', source, group: step.group, forms: [...step.forms] }); break;
      default: this.fail(frame, path, 'unsupported', `Unsupported step type "${(step as { type: unknown }).type}"`);
    }
    return undefined;
  }

  // ---- resources, counters, state and inventory ----

  actorSnapshot(frame: Frame, id: string, path: string): ActorSnapshot {
    return Object.hasOwn(this.staged.actors, id) ? this.staged.actors[id]
      : this.fail(frame, path, 'reference', `Actor "${id}" is not available`);
  }

  private handle(frame: Frame, ref: ResourceRef, path: string, target?: RuntimeValue): ResourceHandle {
    if (target !== undefined) {
      if (!(target instanceof ActorRef)) this.fail(frame, path, 'type', `Expected an actor target, got ${describe(target)}`);
      if (!('track' in ref)) this.fail(frame, path, 'resource', 'Cross-actor changes require an explicit core track');
      return new ResourceHandle(target.id, { track: ref.track });
    }
    if ('track' in ref) return new ResourceHandle(this.ctx.actor, { track: ref.track });
    if ('resource' in ref) return this.at(frame, path, () => this.env(frame).resource(ref.resource));
    return this.value(frame, ref, path, 'resource') as ResourceHandle;
  }

  /** Reads a handle as `{current, max}` where `current` counts what the pool holds (marks for HP/Stress/Armor). */
  private pool(frame: Frame, handle: ResourceHandle, path: string): { current: number; max?: number; marks: boolean; source?: RuntimeSource } {
    const target = handle.target;
    if ('track' in target) {
      const actor = this.actorSnapshot(frame, handle.actor, path);
      if (actor.sheetless) this.fail(frame, path, 'reference', `${actor.name} has no character sheet`);
      if (target.track === 'hope') return { current: actor.tracks.hope.current, max: actor.tracks.hope.max, marks: false };
      // Gold (task N2) holds coins and has no maximum.
      if (target.track === 'gold') return { current: this.at(frame, path, () => optionalGold(actor)).current, marks: false };
      const name = target.track;
      // Task J2: the companion's Stress exists only while the character has a companion.
      const track = name === 'scars' || name === 'permanentHp' || name === 'companionStress'
        ? this.at(frame, path, () => optionalTrack(actor, name)) : actor.tracks[name];
      return { current: track.marked, max: track.max, marks: true };
    }
    if (handle.actor !== this.ctx.actor)
      this.fail(frame, path, 'resource', 'Source-local resources of another actor cannot be changed by this workflow');
    if ('pool' in target) return { ...this.at(frame, path, () => this.poolByKey(target.pool, frame.source)), marks: false };
    const source = this.sourceOf(frame, target.source, path);
    return this.at(frame, path, () => ({ current: this.resourceValue(source, target.resource),
      max: this.capacity(source, target.resource), marks: false, source }));
  }

  private write(frame: Frame, handle: ResourceHandle, path: string, value: number, source?: RuntimeSource): void {
    const target = handle.target;
    if (this.readOnly.has(handle))
      this.fail(frame, path, 'resource', `The pool binding for "${handle.id}" is read-only; bind it with access "write" to spend or change it`);
    if ('track' in target) {
      const actor = this.staged.actors[handle.actor];
      const tracks = actor.tracks;
      if (target.track === 'hope') tracks.hope.current = value;
      else if (target.track === 'gold') optionalGold(actor).current = value;
      else if (target.track === 'scars') {
        // Each scar crosses out one Hope slot (v1 syncDeathState): the Hope maximum shrinks and Hope above it is lost.
        const scars = optionalTrack(actor, 'scars');
        scars.marked = value;
        tracks.hope.max = Math.max(0, scars.max - value);
        tracks.hope.current = Math.min(tracks.hope.current, tracks.hope.max);
      } else if (target.track === 'permanentHp') {
        // Permanently marking HP also marks that many HP (v1 runAction), never beyond the HP slots.
        const permanent = optionalTrack(actor, 'permanentHp');
        tracks.hp.marked = Math.min(tracks.hp.max, tracks.hp.marked + Math.max(0, value - permanent.marked));
        permanent.marked = value;
      } else if (target.track === 'companionStress') optionalTrack(actor, 'companionStress').marked = value;
      else tracks[target.track].marked = value;
    } else if ('pool' in target) (this.staged.pools ??= {})[target.pool] = value;
    else this.writeSlot(source!, frame, path, 'resources', target.resource, value);
  }

  private amount(frame: Frame, value: NumberValue, path: string): number {
    return this.integer(frame, value, path, 0);
  }

  private async spend(frame: Frame, step: Extract<Step, { type: 'spend' }>, path: string): Promise<undefined> {
    const handle = this.handle(frame, step.resource, `${path}/resource`);
    if ('track' in handle.target && UNSPENDABLE_TRACKS.includes(handle.target.track))
      this.fail(frame, `${path}/resource`, 'resource', 'Scars and permanently marked HP cannot pay a cost');
    const amount = this.amount(frame, step.amount, `${path}/amount`);
    const pool = this.pool(frame, handle, `${path}/resource`);
    const next = pool.marks ? pool.current + amount : pool.current - amount;
    if (pool.marks ? next > pool.max! : next < 0)
      throw new RuntimeFailure(path, 'unpayable', `Cannot pay ${amount} ${handle.id}: ${pool.marks
        ? `only ${pool.max! - pool.current} unmarked` : `only ${pool.current} available`}`, frame.calls, amount);
    this.write(frame, handle, path, next, pool.source);
    this.emit({ type: 'spend', resource: toJson(handle), amount, before: pool.current, after: next });
    return undefined;
  }

  private async change(frame: Frame, step: Extract<Step, { type: 'change' }>, path: string): Promise<number> {
    const target = step.target ? this.value(frame, step.target, `${path}/target`, 'actor') : undefined;
    const handle = this.handle(frame, step.resource, `${path}/resource`, target);
    const pool = this.pool(frame, handle, `${path}/resource`);
    const track = 'track' in handle.target ? handle.target.track : undefined;
    const operation = step.operation;
    if (operation === 'gain' && pool.marks || operation === 'mark' && track !== undefined && CURRENT_TRACKS.includes(track))
      this.fail(frame, `${path}/operation`, 'resource', 'Gain Hope or custom points; mark HP, Stress or Armor');
    if (track === 'permanentHp' && operation !== 'mark')
      this.fail(frame, `${path}/operation`, 'resource', 'Permanently marked HP can only be marked');
    // Marking a custom pool subtracts from it, exactly like clearing.
    const lowers = operation === 'clear' || operation === 'mark' && !pool.marks;
    const room = pool.max === undefined ? Number.MAX_SAFE_INTEGER : Math.max(0, pool.max - pool.current);
    let amount: number;
    if (step.amount === 'all') {
      if (operation !== 'clear' && operation !== 'mark') this.fail(frame, `${path}/amount`, 'amount', '"all" is only defined for clear or mark');
      if (!lowers && pool.max === undefined) this.fail(frame, `${path}/amount`, 'amount', 'Cannot mark "all" of an uncapped pool');
      amount = lowers ? pool.current : room;
    } else amount = this.amount(frame, step.amount, `${path}/amount`);
    let next: number;
    if (operation === 'set') {
      if (pool.max !== undefined && amount > pool.max)
        this.fail(frame, `${path}/amount`, 'range', `Cannot set ${handle.id} to ${amount}; the maximum is ${pool.max}`);
      next = amount;
    } else if (operation === 'gain' && !track && pool.max !== undefined) {
      // v1 gains a custom resource to min(room, before + n) (engine.ts runAction), which lowers a value that is above its
      // current capacity (a lowered maximum, or a fuller group).
      next = Math.min(pool.max, pool.current + amount);
    } else {
      // Clearing HP stops at the healing floor: permanently marked HP plus locked HP, never above the HP slots (v1 hpHealingFloor).
      let floor = 0;
      if (track === 'hp' && operation === 'clear') {
        const actor = this.actorSnapshot(frame, handle.actor, path);
        floor = Math.min(pool.current, pool.max!, (actor.tracks.permanentHp?.marked ?? 0) + Math.max(0, actor.lockedHp ?? 0));
      }
      next = lowers ? pool.current - Math.min(amount, pool.current - floor) : pool.current + Math.min(amount, room);
    }
    this.write(frame, handle, path, next, pool.source);
    const actual = Math.abs(next - pool.current);
    this.emit({ type: 'change', resource: toJson(handle), operation, requested: amount, amount: actual, before: pool.current, after: next });
    if (track !== undefined && handle.actor !== this.ctx.actor) this.foreignChange = this.operations.length - 1;
    if (track === 'armor' && operation === 'clear' && handle.actor === this.ctx.actor) await this.armorCleared(amount, actual);
    return actual;
  }

  /** Set while the equipped armor's `armor.cleared` rules run, so their own Armor clears do not run them again. */
  private clearingArmor = false;

  /**
   * Task Z4: an Armor clear of the acting character runs its equipped armor's `armor.cleared` rules (v1 `overflowHope`, which v1's
   * action steps applied on every Armor clear), as `armorCleared` in lifecycle.ts does for the code-owned clears: each rule whose
   * condition holds (`event.armor {requested, cleared}`, read as the armor) stages its literal track changes for the actor, and its
   * report line names the armor's feature, else the armor.
   */
  private async armorCleared(requested: number, cleared: number): Promise<void> {
    if (this.clearingArmor) return;
    const armor = Object.values(this.ctx.sources ?? {}).find(source => source.kind === 'armor' && !source.inactive);
    if (!armor) return;
    this.clearingArmor = true;
    try {
      for (const [index, rule] of armor.automation.rules.entries()) {
        if (rule.trigger.type !== 'event' || rule.trigger.event !== 'armor.cleared') continue;
        const at = `/rules/${index}`;
        const base = this.frame(armor, rule.trigger);
        const scope = this.at(base, `${at}/trigger`, () => eventValue(rule.trigger, { armor: { requested, cleared } }));
        const reacting = { ...this.frame(armor, rule.trigger, scope), rule: rule.id };
        if (rule.condition !== undefined && !this.boolean(reacting, rule.condition, `${at}/condition`)) continue;
        for (const [stepIndex, step] of rule.steps.entries()) {
          if (step.type !== 'change' || !isLiteralTrackChange(step)) continue;
          const amount = await this.change(reacting, step, `${at}/steps/${stepIndex}`);
          const text = literalTrackLine(armor.label ?? armor.name, step, amount);
          this.reports.push(text);
          this.emit({ type: 'report', source: armor.key, text });
        }
      }
    } finally { this.clearingArmor = false; }
  }

  private async changeFear(frame: Frame, step: Extract<Step, { type: 'changeFear' }>, path: string): Promise<undefined> {
    const amount = this.amount(frame, step.amount, `${path}/amount`);
    const fear = this.staged.fear;
    const before = fear.value;
    if (step.operation === 'set' && amount > fear.max)
      this.fail(frame, `${path}/amount`, 'range', `Cannot set Fear to ${amount}; the maximum is ${fear.max}`);
    fear.value = step.operation === 'set' ? amount : step.operation === 'gain'
      ? Math.min(fear.max, before + amount) : Math.max(0, before - amount);
    this.emit({ type: 'changeFear', operation: step.operation, requested: amount, before, after: fear.value });
    return undefined;
  }

  private async use(frame: Frame, step: Extract<Step, { type: 'use' }>, path: string): Promise<undefined> {
    const declaration = frame.declared?.counters.get(step.counter);
    if (!declaration) return this.fail(frame, `${path}/counter`, 'reference', `Undeclared counter "${step.counter}"`);
    const declarationFrame = { ...this.sourceFrame(frame.source), trigger: undefined };
    const max = Math.max(this.integer(declarationFrame, declaration.step.max, `${declaration.path}/max`, 0),
      counterOverride(this.ctx, frame.source, step.counter));
    const used = this.staged.sources[frame.source.key]?.counters?.[step.counter]?.used ?? 0;
    if (used >= max) this.fail(frame, path, 'exhausted', `"${step.counter}" has no uses left (${used} of ${max} used)`);
    // A deferred use only requires a use left; a later rule of the source consumes it (task G2c, v1 deferSourceUse).
    if (step.deferred) return undefined;
    this.writeSlot(frame.source, frame, path, 'counters', step.counter, { used: used + 1, per: declaration.step.per });
    this.emit({ type: 'use', source: frame.source.key, counter: step.counter, used: used + 1, max });
    return undefined;
  }

  private async consumeItem(frame: Frame, step: Extract<Step, { type: 'consumeItem' }>, path: string): Promise<undefined> {
    const amount = this.integer(frame, step.amount, `${path}/amount`, 1);
    const key = frame.source.key;
    const quantity = this.staged.quantities[key];
    if (quantity === undefined) this.fail(frame, path, 'inventory', `No quantity is known for "${frame.source.name}"`);
    if (amount > quantity) this.fail(frame, `${path}/amount`, 'inventory', `Cannot consume ${amount}; only ${quantity} left`);
    this.staged.quantities[key] = quantity - amount;
    this.emit({ type: 'consumeItem', source: key, amount, before: quantity, after: quantity - amount });
    return undefined;
  }

  private async setState(frame: Frame, step: Extract<Step, { type: 'setState' }>, path: string): Promise<undefined> {
    const declaration = frame.declared?.states.get(step.state);
    if (!declaration) return this.fail(frame, `${path}/state`, 'reference', `Undeclared state "${step.state}"`);
    if (step.clear) {
      // Task N2: clearing an optional state removes its saved value.
      if (declaration.step.optional !== true) return this.fail(frame, `${path}/clear`, 'state', 'Only an optional state can be cleared');
      const record = this.sourceRecord(frame.source, frame, path);
      if (record.state) delete record.state[step.state];
      this.emit({ type: 'setState', source: frame.source.key, state: step.state, clear: true });
      return undefined;
    }
    const value = this.value(frame, step.value!, `${path}/value`, storable(declaration.step.valueType));
    const items = Array.isArray(value) ? value as readonly RuntimeValue[] : [value];
    if (items.some(item => typeof item === 'string' && item.length > MAX_STATE_STRING))
      this.fail(frame, `${path}/value`, 'range', `State strings hold at most ${MAX_STATE_STRING} characters`);
    const stored = (Array.isArray(value) ? [...value] : value) as StateValue;
    this.writeSlot(frame.source, frame, path, 'state', step.state, stored);
    this.emit({ type: 'setState', source: frame.source.key, state: step.state, value: stored as JsonValue });
    return undefined;
  }

  // ---- dice ----

  private die(frame: Frame, sides: number, path: string): number {
    const face = (this.ctx.rollDie ?? cryptoDie)(sides);
    if (!Number.isInteger(face) || face < 1 || face > sides)
      this.fail(frame, path, 'dice', `The die roller returned ${face} for a d${sides}`);
    return face;
  }

  private nextRoll(): string {
    return `roll-${++this.rolls}`;
  }

  rollDice(frame: Frame, dice: Dice, path: string, kind: string, pool: string, multiplier = 1): RollRef {
    const count = this.integer(frame, dice.count, `${path}/count`, 0, MAX_DICE) * multiplier;
    if (!Number.isInteger(count) || count < 0 || count > MAX_DICE)
      this.fail(frame, `${path}/count`, 'limit', `A roll uses at most ${MAX_DICE} dice, got ${count}`);
    const sides = this.integer(frame, dice.sides, `${path}/sides`, 2, MAX_SIDES);
    const bonus = dice.bonus === undefined ? 0 : this.number(frame, dice.bonus, `${path}/bonus`);
    const faces = Array.from({ length: count }, () => this.die(frame, sides, path));
    return plainRoll(this.nextRoll(), faces, sides, frame.source.name, kind, pool, bonus);
  }

  private async table(frame: Frame, step: Extract<Step, { type: 'table' }>, path: string): Promise<number> {
    const roll = this.rollDice(frame, step.dice, `${path}/dice`, 'plain', 'dice');
    const total = roll.data.total;
    const index = step.outcomes.findIndex(outcome => total >= outcome.min && total <= (outcome.max ?? outcome.min));
    if (index < 0) this.fail(frame, `${path}/outcomes`, 'table', `No table outcome covers the result ${total}`);
    const outcome = step.outcomes[index];
    this.emit({ type: 'table', roll: toJson(roll), outcome: index, text: outcome.text });
    if (outcome.steps) await this.steps(child(frame), outcome.steps, `${path}/outcomes/${index}/steps`);
    return total;
  }

  /** The posted roll of an after-roll rule. */
  private eventRoll(frame: Frame): RollRef | undefined {
    const event = frame.event;
    return event !== undefined && isRecord(event) && event.roll instanceof RollRef ? event.roll : undefined;
  }

  /**
   * An edit of the posted roll: the run selects the dice, and the host rolls and applies the change when the batch commits
   * (see "Posted-roll changes" in the schema reference). The run never learns the new faces, so the step binds no result.
   */
  private postedEdit(frame: Frame, step: Extract<Step, { type: 'editDice' }>, path: string, roll: RollRef): undefined {
    if (step.as !== undefined)
      this.fail(frame, `${path}/as`, 'unsupported', 'The host applies dice edits of the posted roll, so their result is not available to later steps');
    if (step.operation === 'remove') this.fail(frame, `${path}/operation`, 'unsupported', 'Dice cannot be removed from a posted roll');
    const dice: number[] = [];
    const values: number[] = [];
    roll.data.dice.forEach((die, i) => {
      const scoped = child(frame, { die: dieRecord(die, i) });
      scoped.depth = frame.depth;
      if (!this.boolean(scoped, step.where, `${path}/where`)) return;
      if (die.pool === 'hope' || die.pool === 'fear')
        this.fail(frame, `${path}/where`, 'dice', `Die ${i} is the ${die.pool === 'hope' ? 'Hope' : 'Fear'} die; edit Duality dice with dualityDice`);
      // The host edits only the dice v1 lets a player pick: no Combo Strike dice and no subtracted (disadvantage) dice, unless
      // the edit may change any die (`anyPool`, task I4b: v1's luck charm).
      if (die.pool === 'combo' && !step.anyPool) this.fail(frame, `${path}/where`, 'dice', 'Combo Dice cannot be modified.');
      if (die.pool === 'subtracted' && !step.anyPool)
        this.fail(frame, `${path}/where`, 'dice', `Die ${i} is subtracted from the roll and cannot be edited`);
      // Task H1: a die a feature maximized has no rolled face to edit (not even with anyPool).
      if (die.pool === 'maximized') this.fail(frame, `${path}/where`, 'dice', `Die ${i} was maximized instead of rolled and cannot be edited`);
      dice.push(i);
      if (step.operation === 'set') {
        if (step.value === undefined) this.fail(frame, `${path}/value`, 'value', 'Setting a die requires a value');
        values.push(this.integer(scoped, step.value, `${path}/value`, 1, die.sides));
      }
    });
    // Code `nodice` (task I4b): an after-roll rule with nothing to edit is left off the chat card, as v1 hides its dice triggers then.
    if (!dice.length) this.fail(frame, `${path}/where`, 'nodice', 'No die of the posted roll matches this edit');
    // v1 doubles exactly one damage die; the host does the same.
    if (step.operation === 'double' && dice.length !== 1)
      this.fail(frame, `${path}/where`, 'dice', `Doubling edits exactly one die of the posted roll; this edit selects ${dice.length}`);
    this.emit({ type: 'editDice', source: frame.source.key, from: roll.id, operation: step.operation, dice,
      ...step.operation === 'set' && { values }, ...step.anyPool && { anyPool: true } });
    return undefined;
  }

  /**
   * Task H1 (multi-target dice): the player picks `count` of the event roll's dice that `where` selects (kept dice only), and
   * the host posts the roll again as a new roll without them once the run commits. No face is rolled, so the run knows the
   * result: it binds the number of selected dice that remain. At least one must remain.
   */
  private async repostRoll(frame: Frame, step: Extract<Step, { type: 'repostRoll' }>, path: string): Promise<number> {
    const roll = this.eventRoll(frame);
    if (!roll || roll.id !== 'event-roll' || frame.trigger?.type !== 'roll' || frame.trigger.phase !== 'after')
      return this.fail(frame, path, 'context', 'repostRoll needs the roll in chat an after-roll rule reacts to');
    if (frame.template !== undefined)
      this.fail(frame, path, 'unsupported', 'The host posts a roll in chat again only from a rule\'s own steps, not from a template');
    if (roll.data.hasDuality) this.fail(frame, path, 'unsupported', 'A roll with Duality dice cannot be posted again without some of its dice');
    const eligible: number[] = [];
    roll.data.dice.forEach((die, i) => {
      const scoped = child(frame, { die: dieRecord(die, i) });
      scoped.depth = frame.depth;
      if (!this.boolean(scoped, step.where, `${path}/where`)) return;
      // Only dice that count toward the total and that v1 lets a player pick: no Combo Strike or subtracted dice.
      if (die.pool === 'combo') this.fail(frame, `${path}/where`, 'dice', 'Combo Dice cannot be removed.');
      if (die.pool === 'subtracted') this.fail(frame, `${path}/where`, 'dice', `Die ${i} is subtracted from the roll and cannot be removed`);
      if (!die.kept) this.fail(frame, `${path}/where`, 'dice', `Die ${i} does not count toward the roll and cannot be removed`);
      eligible.push(i);
    });
    if (eligible.length <= step.count)
      this.fail(frame, `${path}/where`, 'unavailable', formatText(stepText(step, 'unavailable'), { source: frame.source.name }));
    const options = eligible.map(i => ({ id: String(i), label: `Die ${i + 1}: ${roll.data.dice[i].face}` }));
    const answer = await this.answer(path, this.provider(frame, 'choose', path)({ prompt: step.prompt, options, min: step.count, max: step.count }));
    const dice = this.selection(frame, answer, options.map(option => option.id), step.count, step.count, path).map(Number).sort((a, b) => a - b);
    this.emit({ type: 'repostRoll', source: frame.source.key, from: roll.id, dice, ...step.label !== undefined && { label: step.label },
      ...step.consequence !== undefined && { consequence: step.consequence } });
    return eligible.length - step.count;
  }

  private async editDice(frame: Frame, step: Extract<Step, { type: 'editDice' }>, path: string): Promise<RollRef | undefined> {
    const roll = this.value(frame, step.roll, `${path}/roll`, 'roll') as RollRef;
    if (roll.id === 'event-roll' && frame.template !== undefined)
      this.fail(frame, path, 'unsupported', 'The host applies dice edits of the roll in chat only from a rule\'s own steps, not from a template');
    if (roll.id === 'event-roll' && frame.trigger?.type === 'roll' && frame.trigger.phase === 'after')
      return this.postedEdit(frame, step, path, roll);
    const before = roll.data;
    const dice = before.dice.map((die, i) => {
      const scoped = child(frame, { die: dieRecord(die, i) });
      scoped.depth = frame.depth;
      if (!this.boolean(scoped, step.where, `${path}/where`)) return die;
      if (die.pool === 'hope' || die.pool === 'fear')
        this.fail(frame, `${path}/where`, 'dice', `Die ${i} is the ${die.pool === 'hope' ? 'Hope' : 'Fear'} die; edit Duality dice with dualityDice`);
      switch (step.operation) {
        case 'reroll': return { ...die, face: this.die(frame, die.sides, path) };
        case 'double': return { ...die, face: die.face * 2 };
        case 'remove': return { ...die, kept: false };
        case 'set': {
          if (step.value === undefined) return this.fail(frame, `${path}/value`, 'value', 'Setting a die requires a value');
          return { ...die, face: this.integer(scoped, step.value, `${path}/value`, 1, die.sides) };
        }
        default: return this.fail(frame, `${path}/operation`, 'unsupported', `Unsupported dice operation "${String(step.operation)}"`);
      }
    });
    const kept = (list: readonly RollDie[]) => list.reduce((sum, die) => sum + (die.kept ? die.face : 0), 0);
    const total = before.total - kept(before.dice) + kept(dice);
    const edited = new RollRef(this.nextRoll(), { ...before, tags: [...before.tags], dice, total });
    this.emit({ type: 'editDice', operation: step.operation, from: roll.id, roll: toJson(edited) });
    return edited;
  }

  // ---- interactions ----

  /** A {@link NestedRuns} handle for one roll interaction; it accepts joins only while `during` waits for the answer. */
  private nested(): { handle: NestedRuns; during<T>(work: () => Answer<T>): Promise<T | typeof CANCELLED> } {
    let open = true;
    const handle: NestedRuns = {
      state: () => structuredClone(this.staged),
      join: (state, operations) => {
        if (!open) throw new Error('Runs can join a workflow only while its roll is pending');
        if (!state || typeof state !== 'object' || !Object.hasOwn(state.actors ?? {}, this.ctx.actor))
          throw new Error(`Joined runs must keep the acting actor "${this.ctx.actor}"`);
        if (!Array.isArray(operations) || operations.some(op => !op || typeof op !== 'object' || typeof op.type !== 'string'))
          throw new Error('Joined runs must hand over their operations as a list');
        const copy = structuredClone(state);
        this.staged.actors = copy.actors;
        this.staged.fear = copy.fear;
        this.staged.sources = copy.sources;
        this.staged.quantities = copy.quantities;
        for (const operation of operations) this.emit(structuredClone(operation));
      },
      operations: () => structuredClone(this.operations),
      pending: () => open,
    };
    return {
      handle,
      during: async work => {
        try { return await work(); } finally { open = false; }
      },
    };
  }

  private provider<K extends keyof Interactions>(frame: Frame, name: K, path: string): NonNullable<Interactions[K]> {
    const provider = this.ctx.interactions?.[name];
    return provider ? provider.bind(this.ctx.interactions) as NonNullable<Interactions[K]>
      : this.fail(frame, path, 'interaction', `This workflow needs a "${name}" interaction, but none is available here`);
  }

  private async answer<T>(path: string, pending: Answer<T>): Promise<T> {
    const result = await pending;
    if (result === CANCELLED) throw new Cancelled(path);
    return result as T;
  }

  /** Evaluates min/max selection bounds; an expression maximum must stay within its declared maxLimit. */
  private bounds(frame: Frame, step: { min: NumberValue; max: NumberValue; maxLimit?: number }, path: string): { min: number; max: number } {
    const min = this.integer(frame, step.min, `${path}/min`, 0);
    const max = this.integer(frame, step.max, `${path}/max`, 0);
    if (typeof step.max !== 'number' && step.maxLimit !== undefined && max > step.maxLimit)
      this.fail(frame, `${path}/max`, 'limit', `The maximum ${max} exceeds the declared maxLimit ${step.maxLimit}`);
    if (min > max) this.fail(frame, `${path}/min`, 'range', `The minimum ${min} exceeds the maximum ${max}`);
    return { min, max };
  }

  /** Checks a selection answer: distinct known IDs, count within bounds. */
  private selection(frame: Frame, answer: unknown, known: readonly string[], min: number, max: number, path: string): string[] {
    if (!Array.isArray(answer) || answer.some(id => typeof id !== 'string'))
      this.fail(frame, path, 'interaction', 'The selection must be a list of IDs');
    const ids = answer as string[];
    if (new Set(ids).size !== ids.length) this.fail(frame, path, 'interaction', 'The selection contains duplicates');
    const unknown = ids.find(id => !known.includes(id));
    if (unknown !== undefined) this.fail(frame, path, 'interaction', `"${unknown}" is not an available option`);
    if (ids.length < min || ids.length > max)
      this.fail(frame, path, 'interaction', `Select ${min === max ? min : `${min} to ${max}`}, got ${ids.length}`);
    return ids;
  }

  /** Task TX2c: `key` is the plural texts.json key of the blocker (`blocked.atLeast.options`, `.targets`, `.entities`). */
  private available(frame: Frame, count: number, min: number, key: string, path: string, vars: TextVars = {}): void {
    if (count < min) this.fail(frame, path, 'unavailable', sharedPlural(key, min, { ...vars, min, count }));
  }

  private async choose(frame: Frame, step: Extract<Step, { type: 'choose' }>, path: string): Promise<RuntimeValue> {
    const { options, min, max: limit } = this.choiceOptions(frame, step, path);
    if (limit === 0) return Object.freeze([]);
    const answer = await this.answer(path, this.provider(frame, 'choose', path)({ prompt: step.prompt, options, min, max: limit,
      ...(step.inline && { binding: step.as }) }));
    return Object.freeze(this.selection(frame, answer, options.map(option => option.id), min, limit, path));
  }

  /**
   * The options a `choose` step offers now and its bounds (`max` limited to the options), or a failure; task I6: also read by the
   * rest dialog for a downtime move's choices (`ruleChoice`).
   */
  choiceOptions(frame: Frame, step: Extract<Step, { type: 'choose' }>, path: string, checkAvailable = true): { options: { id: string; label: string }[]; min: number; max: number } {
    if (step.inline && (!step.options || step.optionsFrom || step.min !== 1 || step.max !== 1
        || step.options.some(option => option.condition !== undefined)))
      this.fail(frame, `${path}/inline`, 'presentation', 'An inline choice needs unconditional explicit options and exactly one selection');
    const options: { id: string; label: string }[] = [];
    if (step.options) {
      step.options.forEach((option, j) => {
        if (option.condition === undefined || this.boolean(frame, option.condition, `${path}/options/${j}/condition`))
          options.push({ id: option.id, label: option.label });
      });
    } else if (step.optionsFrom) {
      const from = step.optionsFrom;
      const items = this.value(frame, from.collection, `${path}/optionsFrom/collection`);
      if (!Array.isArray(items)) this.fail(frame, `${path}/optionsFrom/collection`, 'type', `Expected a collection, got ${describe(items)}`);
      if (frame.locals.has(from.item)) this.fail(frame, `${path}/optionsFrom/item`, 'duplicate', `"locals.${from.item}" already exists`);
      for (const item of items as readonly RuntimeValue[]) {
        const scoped = child(frame);
        scoped.depth = frame.depth;
        scoped.locals.set(from.item, item);
        if (from.condition !== undefined && !this.boolean(scoped, from.condition, `${path}/optionsFrom/condition`)) continue;
        const id = this.value(scoped, from.id, `${path}/optionsFrom/id`, 'string') as string;
        if (options.some(option => option.id === id)) this.fail(frame, `${path}/optionsFrom/id`, 'duplicate', `Duplicate choice "${id}"`);
        options.push({ id, label: this.value(scoped, from.label, `${path}/optionsFrom/label`, 'string') as string });
      }
    } else this.fail(frame, path, 'choice', 'A choice requires options or optionsFrom');
    const { min, max } = this.bounds(frame, step, path);
    if (checkAvailable) this.available(frame, options.length, min, 'blocked.atLeast.options', path);
    return { options, min, max: Math.min(max, options.length) };
  }

  /** Task I6: checks a selection answer of a `choose` step read through `ruleChoice` (distinct known IDs within its bounds). */
  checkSelection(frame: Frame, answer: unknown, known: readonly string[], min: number, max: number, path: string): string[] {
    return this.selection(frame, answer, known, min, max, path);
  }

  private async selectTargets(frame: Frame, step: Extract<Step, { type: 'selectTargets' }>, path: string): Promise<RuntimeValue> {
    const candidates: ActorSnapshot[] = [];
    // Only actors with a snapshot are offered: a party member known by identity alone could be chosen but never acted on
    // (host-linked actor data, task K). The party tells whether a snapshot actor's player is connected.
    const connected = new Map((this.ctx.party ?? []).map(member => [member.id, member.connected]));
    for (const actor of Object.values(this.staged.actors)) {
      // Task K8: an actor known by identity only is offered to `anyActor` alone (v1 anyActor: any active actor, NPC tokens included).
      if (actor.sheetless && step.from !== 'anyActor') continue;
      if (step.from === 'connectedParty' && (actor.connected ?? connected.get(actor.id)) !== true && actor.id !== this.ctx.actor) continue;
      if (actor.id === this.ctx.actor && !step.includeSelf) continue;
      if (step.filter !== undefined) {
        const scoped = child(frame, { candidate: new ActorRef(actor.id) });
        scoped.depth = frame.depth;
        if (!this.boolean(scoped, step.filter, `${path}/filter`)) continue;
      }
      candidates.push(actor);
    }
    const { min, max } = this.bounds(frame, step, path);
    this.available(frame, candidates.length, min, 'blocked.atLeast.targets', path);
    // Task K8: every candidate, without a prompt (v1's party and allActors targets).
    if (step.all) {
      if (candidates.length > max)
        this.fail(frame, `${path}/max`, 'choice', `${candidates.length} targets are available, more than the ${max} this step allows`);
      return Object.freeze(candidates.map(actor => new ActorRef(actor.id)));
    }
    const limit = Math.min(max, candidates.length);
    if (limit === 0) return Object.freeze([]);
    const answer = await this.answer(path, this.provider(frame, 'selectTargets', path)({ prompt: step.prompt,
      candidates: candidates.map(actor => ({ id: actor.id, name: actor.name })), min, max: limit }));
    return Object.freeze(this.selection(frame, answer, candidates.map(actor => actor.id), min, limit, path).map(id => new ActorRef(id)));
  }

  private async selectEntities(frame: Frame, step: Extract<Step, { type: 'selectEntities' }>, path: string): Promise<RuntimeValue> {
    if (!frame.declared?.entities.has(step.kind))
      this.fail(frame, `${path}/kind`, 'reference', `This source creates no "${step.kind}" entities`);
    const candidates: EntityState[] = [];
    for (const entity of this.staged.sources[frame.source.key]?.entities ?? []) {
      if (entity.kind !== step.kind) continue;
      if (step.filter !== undefined) {
        const scoped = child(frame, { candidate: new EntityRef(frame.source.key, entity.id) });
        scoped.depth = frame.depth;
        if (!this.boolean(scoped, step.filter, `${path}/filter`)) continue;
      }
      candidates.push(entity);
    }
    const { min, max } = this.bounds(frame, step, path);
    this.available(frame, candidates.length, min, 'blocked.atLeast.entities', path, { kind: step.kind });
    const limit = Math.min(max, candidates.length);
    if (limit === 0) return Object.freeze([]);
    const answer = await this.answer(path, this.provider(frame, 'selectEntities', path)({ prompt: step.prompt,
      candidates: candidates.map(entity => ({ id: entity.id, kind: entity.kind, name: entity.name })), min, max: limit }));
    return Object.freeze(this.selection(frame, answer, candidates.map(entity => entity.id), min, limit, path)
      .map(id => new EntityRef(frame.source.key, id)));
  }

  /**
   * Task I4b: the player picks dice of a roll in a dice picker; binds their positions in the roll's `dice`, ascending. Too few
   * selectable dice fail the run with code `nodice` before anything is asked, so an after-roll rule with no die to pick is left
   * off the chat card, as v1 hides its dice triggers then.
   */
  private async selectDice(frame: Frame, step: Extract<Step, { type: 'selectDice' }>, path: string): Promise<RuntimeValue> {
    const roll = this.value(frame, step.roll, `${path}/roll`, 'roll') as RollRef;
    const dice: DiceRequest['dice'] = [];
    roll.data.dice.forEach((die, i) => {
      if (step.where !== undefined) {
        const scoped = child(frame, { die: dieRecord(die, i) });
        scoped.depth = frame.depth;
        if (!this.boolean(scoped, step.where, `${path}/where`)) return;
      }
      dice.push({ index: i, sides: die.sides, face: die.face, kept: die.kept, source: die.source });
    });
    const { min, max } = this.bounds(frame, step, path);
    if (dice.length < min)
      this.fail(frame, path, 'nodice', `At least ${min} ${min === 1 ? 'die is' : 'dice are'} required, but only ${dice.length} can be selected`);
    const limit = Math.min(max, dice.length);
    if (limit === 0) return Object.freeze([]);
    const answer = await this.answer(path, this.provider(frame, 'selectDice', path)({ prompt: step.prompt, dice, min, max: limit }));
    if (!Array.isArray(answer) || answer.some(index => typeof index !== 'number'))
      this.fail(frame, path, 'interaction', 'The selection must be a list of die indexes');
    const chosen = answer as number[];
    if (new Set(chosen).size !== chosen.length) this.fail(frame, path, 'interaction', 'The selection contains duplicates');
    const unknown = chosen.find(index => !dice.some(die => die.index === index));
    if (unknown !== undefined) this.fail(frame, path, 'interaction', `Die ${unknown} cannot be selected`);
    if (chosen.length < min || chosen.length > limit)
      this.fail(frame, path, 'interaction', `Select ${min === limit ? min : `${min} to ${limit}`}, got ${chosen.length}`);
    return Object.freeze([...chosen].sort((a, b) => a - b));
  }

  private async requestAmount(frame: Frame, step: Extract<Step, { type: 'requestAmount' }>, path: string): Promise<number> {
    const { min, max } = this.bounds(frame, step, path);
    const answer = await this.answer(path, this.provider(frame, 'requestAmount', path)({ prompt: step.prompt, min, max, as: step.as,
      ...(step.inline && { binding: step.as }), ...step.submit !== undefined && { submit: step.submit } }));
    if (typeof answer !== 'number' || !Number.isInteger(answer) || answer < min || answer > max)
      this.fail(frame, path, 'interaction', `Enter a whole number from ${min} to ${max}`);
    return answer;
  }

  private async requestRoll(frame: Frame, step: Extract<Step, { type: 'requestRoll' }>, path: string): Promise<RollRef> {
    const trait = step.trait === undefined ? undefined
      : typeof step.trait === 'string' ? step.trait : this.value(frame, step.trait, `${path}/trait`, 'string') as string;
    const difficulty = step.difficulty === undefined ? undefined : this.number(frame, step.difficulty, `${path}/difficulty`);
    // Task Z4: the numbers the posted roll carries by name (`v2record:` tags), read by after-roll rules with `rollRecord`.
    let record: Record<string, number> | undefined;
    for (const [name, value] of Object.entries(step.record ?? {})) {
      const n = this.number(frame, value, `${path}/record/${name}`);
      if (!Number.isInteger(n) || n < 0 || n > 1000000) this.fail(frame, `${path}/record/${name}`, 'value', `A roll record is a whole number from 0 to 1000000, not ${n}`);
      (record ??= {})[name] = n;
    }
    const request: RollRequest = { ...trait !== undefined && { trait }, ...record && { record },
      origin: { source: frame.source.key, ...frame.rule && { rule: frame.rule }, ...step.action && { action: step.action } },
      attack: step.attack === true, reaction: step.reaction === true, ...difficulty !== undefined && { difficulty },
      ...step.weapon !== undefined && { weapon: step.weapon }, ...step.weaponEffect !== undefined && { weaponEffect: step.weaponEffect } };
    const blocker = this.ctx.rollAvailability?.(request);
    if (blocker) this.fail(frame, path, 'unavailable', blocker);
    if (this.segment) this.fail(frame, path, 'context', SUMMON_REQUESTED_ROLL);
    this.requestedRoll = true;
    const nested = this.nested();
    const answer = await this.answer(path, nested.during(() => this.provider(frame, 'requestRoll', path)(request, nested.handle)));
    const roll = this.at(frame, path, () => checkRollData(answer, 'Requested roll'));
    const ref = new RollRef(this.nextRoll(), roll);
    this.emit({ type: 'requestRoll', roll: toJson(ref) });
    return ref;
  }

  private async requestChatRoll(frame: Frame, step: Extract<Step, { type: 'requestChatRoll' }>, path: string): Promise<undefined> {
    const count = this.number(frame, step.count, `${path}/count`);
    if (!Number.isInteger(count) || count < 0 || count > 1000) this.fail(frame, `${path}/count`, 'value', 'The dice count must be a whole number from 0 to 1000');
    if (step.minimumCount !== undefined && count < step.minimumCount)
      this.fail(frame, `${path}/count`, 'unavailable', stepText(step, 'unavailable'));
    const base = step.base && { label: step.base.label, value: this.number(frame, step.base.value, `${path}/base/value`) };
    if (base && !Number.isInteger(base.value)) this.fail(frame, `${path}/base/value`, 'value', 'The base must be a whole number');
    const bonus = step.bonus === undefined ? undefined : this.number(frame, step.bonus, `${path}/bonus`);
    if (bonus !== undefined && (!Number.isInteger(bonus) || bonus < 0)) this.fail(frame, `${path}/bonus`, 'value', 'The bonus must be a whole number of at least 0');
    // Task I5: the consequence's own placeholders are filled now; `{result}` is left for the host, which knows the total.
    const consequence = step.consequence === undefined ? undefined : step.values === undefined ? step.consequence
      : this.formatted(frame, step.consequence, step.values, path, 'consequence', step.host ? ['result', 'fear'] : ['result']).slice(0, 1000);
    // Task I5: the host rolls and posts it with the run's commit (in its transaction), so nothing is posted before the host applies it.
    if (step.host) {
      if (count < 1) this.fail(frame, `${path}/count`, 'value', 'A host-posted roll needs at least one die');
      this.emit({ type: 'hostRoll', source: frame.source.key, label: step.label, count, sides: step.sides!,
        ...bonus !== undefined && bonus > 0 && { bonus }, ...step.damage !== undefined && { damage: step.damage },
        ...consequence !== undefined && { consequence } });
      return undefined;
    }
    const request: ChatRollRequest = { label: step.label, count, ...step.sides !== undefined && { sides: step.sides },
      ...step.keep !== undefined && { keep: step.keep }, ...base && { base },
      ...step.damage !== undefined && { damage: step.damage }, ...bonus !== undefined && { bonus },
      ...step.spent !== undefined && { spent: step.spent }, ...step.spentOne !== undefined && { spentOne: step.spentOne },
      ...consequence !== undefined && { consequence }, ...step.action !== undefined && { action: step.action },
      origin: { source: frame.source.key, ...frame.rule && { rule: frame.rule } } };
    const answer = await this.answer(path, this.provider(frame, 'requestChatRoll', path)(request));
    if (answer !== true) this.fail(frame, path, 'interaction', 'The roll was not sent');
    this.emit({ type: 'requestChatRoll', label: step.label, count, ...step.sides !== undefined && { sides: step.sides },
      ...step.keep !== undefined && { keep: step.keep }, ...base && { base },
      ...step.damage !== undefined && { damage: step.damage }, ...bonus !== undefined && { bonus },
      ...step.spent !== undefined && { spent: step.spent },
      ...consequence !== undefined && { consequence }, ...step.action !== undefined && { action: step.action } });
    return undefined;
  }

  private async requestDamage(frame: Frame, step: Extract<Step, { type: 'requestDamage' }>, path: string): Promise<undefined> {
    const critical = step.critical === undefined ? undefined : this.boolean(frame, step.critical, `${path}/critical`);
    const origin = { source: frame.source.key, ...frame.rule && { rule: frame.rule } };
    let request: DamageRequest;
    if (step.weapon !== undefined) {
      // The damage of the posted roll's weapon (task G2c); its Fear die initializes options that read the attack's Fear.
      const roll = this.eventRoll(frame)?.data;
      if (!roll?.weapon || !roll.weaponName) this.fail(frame, `${path}/weapon`, 'unavailable', 'The roll has no weapon to roll damage for');
      request = { weapon: roll.weaponName, ...roll.hasDuality && { attackFear: roll.fear },
        ...step.halfProficiency && { halfProficiency: true }, ...critical !== undefined && { critical }, origin };
    } else {
      const dice = step.dice!;
      const { sides, bonus } = dice;
      const count = this.number(frame, dice.count, `${path}/dice/count`);
      if (!Number.isInteger(count) || count < 0 || count > 1000) this.fail(frame, `${path}/dice/count`, 'value', 'The dice count must be a whole number from 0 to 1000');
      if (typeof sides !== 'number' || bonus !== undefined && typeof bonus !== 'number')
        this.fail(frame, `${path}/dice`, 'value', 'The damage dice must be literal numbers');
      request = { dice: { count, sides, ...bonus !== undefined && { bonus } },
        ...step.damageType !== undefined && { damageType: step.damageType },
        ...step.fixed !== undefined && { fixed: step.fixed }, ...step.extraDice !== undefined && { extraDice: step.extraDice },
        ...step.spellcastCount !== undefined && { spellcastCount: step.spellcastCount },
        ...critical !== undefined && { critical }, ...step.spell && { spell: true }, origin };
    }
    const nested = this.nested();
    const answer = await this.answer(path, nested.during(() => this.provider(frame, 'requestDamage', path)(request, nested.handle)));
    if (answer !== true) this.fail(frame, path, 'interaction', 'The damage roll was not sent');
    const { origin: _origin, ...fields } = request;
    this.emit({ type: 'requestDamage', ...fields });
    return undefined;
  }

  // ---- composition ----

  private async forEach(frame: Frame, step: Extract<Step, { type: 'forEach' }>, path: string): Promise<RuntimeValue | undefined> {
    const list = this.forEachItems(frame, step, path);
    const collected: RuntimeValue[] = [];
    for (const [position, item] of list.entries()) {
      const body = child(frame);
      body.locals.set(step.item, item);
      if (step.index !== undefined) body.locals.set(step.index, position);
      await this.steps(body, step.steps, `${path}/steps`);
      if (step.collect !== undefined) collected.push(this.value(body, step.collect, `${path}/collect`));
    }
    return step.collect === undefined ? undefined : Object.freeze(collected);
  }

  /**
   * Task L2b: a `forEach` that only collects (no body steps) evaluated synchronously, for the code-owned pipelines that read a
   * rule's steps as declarations (the damage resolution's consequences).
   */
  collectItems(frame: Frame, step: Extract<Step, { type: 'forEach' }>, path: string): readonly RuntimeValue[] {
    const list = this.forEachItems(frame, step, path);
    if (step.steps.length || step.collect === undefined)
      this.fail(frame, path, 'collect', 'The damage resolution applies only a forEach that collects values and has no steps');
    return list.map((item, position) => {
      const body = child(frame);
      body.locals.set(step.item, item);
      if (step.index !== undefined) body.locals.set(step.index, position);
      return this.value(body, step.collect!, `${path}/collect`);
    });
  }

  /** The checked collection of a `forEach`, shared by the workflow and passive-stat paths. */
  private forEachItems(frame: Frame, step: Extract<Step, { type: 'forEach' }>, path: string): readonly RuntimeValue[] {
    const items = this.value(frame, step.collection, `${path}/collection`);
    if (!Array.isArray(items)) this.fail(frame, `${path}/collection`, 'type', `Expected a collection, got ${describe(items)}`);
    const list = items as readonly RuntimeValue[];
    if (!Number.isInteger(step.maxIterations) || step.maxIterations < 1 || step.maxIterations > MAX_RUNTIME_ITEMS)
      this.fail(frame, `${path}/maxIterations`, 'limit', `maxIterations must be 1-${MAX_RUNTIME_ITEMS}`);
    if (list.length > step.maxIterations)
      this.fail(frame, `${path}/collection`, 'limit', `The collection has ${list.length} items, more than maxIterations ${step.maxIterations}`);
    if (frame.locals.has(step.item)) this.fail(frame, `${path}/item`, 'duplicate', `"locals.${step.item}" already exists`);
    if (step.index !== undefined && (step.index === step.item || frame.locals.has(step.index)))
      this.fail(frame, `${path}/index`, 'duplicate', `"locals.${step.index}" already exists`);
    if ((step.collect === undefined) !== (step.as === undefined))
      this.fail(frame, path, 'collect', 'collect and as must be used together');
    return list;
  }

  /** Evaluates arguments against exact parameters; omitted optionals become absent. */
  private arguments(frame: Frame, args: Record<string, Value>, parameters: Record<string, ValueType>, path: string,
    what: string): Record<string, RuntimeValue> {
    if (typeof args !== 'object' || args === null || Array.isArray(args)) this.fail(frame, path, 'argument', 'Arguments must be an object');
    const unknown = Object.keys(args).find(key => !Object.hasOwn(parameters, key));
    if (unknown !== undefined) this.fail(frame, `${path}/${unknown}`, 'argument', `${what} has no parameter "${unknown}"`);
    const out: Record<string, RuntimeValue> = {};
    for (const [name, type] of Object.entries(parameters)) {
      if (!Object.hasOwn(args, name)) {
        if (typeof type === 'object' && 'optional' in type) { out[name] = ABSENT; continue; }
        this.fail(frame, `${path}/${name}`, 'argument', `Missing argument "${name}" for ${what}`);
      }
      out[name] = this.at(frame, `${path}/${name}`, () =>
        adapt(evaluateValue(args[name], this.env(frame), type), type, `Argument "${name}"`));
    }
    return out;
  }

  private async call(frame: Frame, step: Extract<Step, { type: 'call' }>, path: string): Promise<RuntimeValue | undefined> {
    const { template, inner, base } = this.templateFrame(frame, step, path);
    await this.steps(inner, template.steps, `${base}/steps`);
    return this.templateResult(template, inner, base);
  }

  /** The label of the rule a frame runs for (inside a template, the rule that called it): a transform or summon prompt. */
  private promptLabel(frame: Frame): string {
    const id = frame.rule ?? frame.caller ?? '';
    return ruleText(frame.source.automation.rules.find(item => item.id === id) ?? { id }, 'label');
  }

  /** Resolves a template call and evaluates its arguments, shared by the workflow and passive-stat paths. */
  private templateFrame(frame: Frame, step: Extract<Step, { type: 'call' }>, path: string): { template: Template; inner: Frame; base: string } {
    const template = this.templates.get(step.template);
    if (!template) return this.fail(frame, `${path}/template`, 'reference', `Unknown template "${step.template}"`);
    if (frame.calls.includes(template.id))
      this.fail(frame, `${path}/template`, 'cycle', `Template cycle: ${[...frame.calls, template.id].join(' -> ')}`);
    const params = this.arguments(frame, step.args, template.parameters, `${path}/args`, `template "${template.id}"`);
    const inner: Frame = { source: frame.source, template: template.id, params, results: new Map(), locals: new Map(),
      trigger: frame.trigger, depth: frame.depth + 1, calls: [...frame.calls, template.id], caller: frame.rule ?? frame.caller };
    return { template, inner, base: `/templates/${template.id}` };
  }

  private templateResult(template: Template, inner: Frame, base: string): RuntimeValue | undefined {
    if (!template.returns) return undefined;
    return this.value(inner, template.returns.value, `${base}/returns/value`, template.returns.type);
  }

  // ---- passive stats (synchronous) ----

  /**
   * Runs passive steps synchronously, evaluating only `modify` and source-lifetime `grant` steps whose stat is in
   * `stats`. Other passive declarations are skipped unevaluated; `let`, `branch`, `forEach` and `call` run as usual.
   */
  passiveStatSteps(frame: Frame, steps: readonly Step[], path: string, stats: ReadonlySet<string>): void {
    if (frame.depth > MAX_WORKFLOW_DEPTH) this.fail(frame, path, 'limit', `Workflow depth exceeds ${MAX_WORKFLOW_DEPTH}`);
    if (!Array.isArray(steps)) this.fail(frame, path, 'value', 'Expected an ordered list of steps');
    for (const [i, step] of steps.entries()) {
      const at = `${path}/${i}`;
      this.charge(frame, at, 1);
      if (typeof step !== 'object' || step === null || typeof step.type !== 'string')
        this.fail(frame, at, 'value', 'Expected a step object with a type');
      const problem = contextProblem(step, frame.trigger, frame.source.inventory === true);
      if (problem) this.fail(frame, at, 'context', problem);
      this.bind(frame, step, at, this.passiveStatStep(frame, step, at, stats));
    }
  }

  /** Runs the steps of a passive roll modifier rule (see `isPassiveRollModifier`), synchronously. */
  passiveRollSteps(frame: Frame, steps: readonly Step[], path: string): void {
    for (const [i, step] of steps.entries()) {
      const at = `${path}/${i}`;
      this.charge(frame, at, 1);
      if (step.type !== 'rollModifier') this.fail(frame, at, 'context', `${step.type} cannot run in a passive roll modifier`);
      this.declarative(frame, step, at);
    }
  }

  private passiveStatStep(frame: Frame, step: Step, path: string, stats: ReadonlySet<string>): RuntimeValue | undefined {
    switch (step.type) {
      case 'resource': case 'bindPool': case 'counter': case 'state':
        if (frame.template || frame.depth !== 1)
          this.fail(frame, path, 'declaration', 'Declarations belong directly in an unconditional passive rule');
        return undefined;
      case 'modify': case 'grant':
        if (stats.has(step.stat)) this.declarative(frame, step, path);
        return undefined;
      // Task F4: a generated weapon's own modifiers apply while it is the character's active weapon.
      case 'generatedWeapon':
        if (this.ctx.generatedWeapon === step.name)
          (step.steps ?? []).forEach((modify, i) => {
            if (modify.type !== 'modify') this.fail(frame, `${path}/steps/${i}`, 'context', 'A generated weapon applies only modify steps');
            if (stats.has(modify.stat)) this.declarative(frame, modify, `${path}/steps/${i}`);
          });
        return undefined;
      case 'let': return this.value(frame, step.value, `${path}/value`);
      case 'branch': {
        const condition = this.boolean(frame, step.condition, `${path}/condition`);
        if (condition) this.passiveStatSteps(child(frame), step.then, `${path}/then`, stats);
        else if (step.else) this.passiveStatSteps(child(frame), step.else, `${path}/else`, stats);
        return undefined;
      }
      case 'forEach': {
        const list = this.forEachItems(frame, step, path);
        const collected: RuntimeValue[] = [];
        for (const [position, item] of list.entries()) {
          const body = child(frame);
          body.locals.set(step.item, item);
          if (step.index !== undefined) body.locals.set(step.index, position);
          this.passiveStatSteps(body, step.steps, `${path}/steps`, stats);
          if (step.collect !== undefined) collected.push(this.value(body, step.collect, `${path}/collect`));
        }
        return step.collect === undefined ? undefined : Object.freeze(collected);
      }
      case 'call': {
        const { template, inner, base } = this.templateFrame(frame, step, path);
        this.passiveStatSteps(inner, template.steps, `${base}/steps`, stats);
        return this.templateResult(template, inner, base);
      }
      default:
        if (PASSIVE_ONLY.has(step.type)) return undefined;
        return this.fail(frame, path, 'context', `${step.type} cannot run in a passive rule`);
    }
  }

  private async handler(frame: Frame, step: Extract<Step, { type: 'handler' }>, path: string): Promise<RuntimeValue | undefined> {
    const handlers = this.ctx.handlers ?? {};
    if (!Object.hasOwn(handlers, step.handler))
      return this.fail(frame, `${path}/handler`, 'handler', `No registered handler "${step.handler}"`);
    const registered = handlers[step.handler];
    const args = Object.freeze(this.arguments(frame, step.args, registered.signature.parameters, `${path}/args`, `handler "${step.handler}"`));
    const api: HandlerApi = {
      actor: this.ctx.actor,
      source: { key: frame.source.key, id: frame.source.id, name: frame.source.name, category: frame.source.category },
      emit: operation => {
        if (typeof operation?.type !== 'string') this.fail(frame, path, 'handler', `Handler "${step.handler}" emitted an operation without a type`);
        this.emit(structuredClone(operation) as Operation);
      },
      consume: steps => this.charge(frame, path, steps),
    };
    let output: RuntimeValue | undefined;
    try { output = await registered.run(args, api); }
    catch (error) {
      if (error instanceof RuntimeFailure || error instanceof Cancelled) throw error;
      this.fail(frame, path, 'handler', `Handler "${step.handler}" failed: ${error instanceof Error ? error.message : String(error)}`);
    }
    const type = registered.signature.output;
    if (!type) {
      if (output !== undefined) this.fail(frame, path, 'handler', `Handler "${step.handler}" returned a value but declares no output`);
      return undefined;
    }
    if (output === undefined) this.fail(frame, path, 'handler', `Handler "${step.handler}" returned nothing; it declares an output`);
    return this.at(frame, path, () => adapt(output!, type, `Handler "${step.handler}" output`));
  }

  // ---- effects, entities and modes ----

  private effectsOf(frame: Frame, holder: string, path: string): { id: string; key: string; source?: string; protected?: boolean; group?: string; tags?: readonly string[] }[] {
    if (holder.startsWith('entity:')) {
      let list = this.entityEffects.get(holder);
      if (!list) { list = []; this.entityEffects.set(holder, list); }
      return list;
    }
    return this.actorSnapshot(frame, holder, path).effects;
  }

  private removeEffects(holder: string, list: { id: string; key: string; source?: string; protected?: boolean; group?: string; tags?: readonly string[] }[],
    match: (effect: { id: string; key: string; source?: string }) => boolean, reason: string): void {
    for (let i = list.length - 1; i >= 0; i--) {
      if (!match(list[i])) continue;
      const [removed] = list.splice(i, 1);
      this.emit({ type: 'removeEffect', holder, id: removed.id, key: removed.key, reason });
    }
  }

  private newId(frame: Frame, path: string): string {
    const id = this.ctx.createId ? this.ctx.createId() : randomId();
    if (typeof id !== 'string' || id.length < 1 || id.length > 300)
      this.fail(frame, path, 'value', 'The effect ID provider must return 1-300 characters');
    return id;
  }

  /** Applies an effect definition to a holder; bindings are evaluated now and become the effect's params. */
  private apply(frame: Frame, effect: Effect, holder: string, path: string): EffectRef {
    const bindings = Object.fromEntries(Object.entries(effect.bindings ?? {})
      .map(([key, value]) => [key, toJson(this.value(frame, value, `${path}/bindings/${key}`))]));
    const list = this.effectsOf(frame, holder, path);
    // Task I3: a grouped effect first replaces the holder's other effects of its group (v1 addEffect), then its stacking applies.
    if (effect.group !== undefined)
      this.removeEffects(holder, list, other => (other as { group?: string }).group === effect.group && !(other as { protected?: boolean }).protected, 'replaced');
    if (effect.stacking === 'replaceKey') this.removeEffects(holder, list, other => other.key === effect.key && !(other as { protected?: boolean }).protected, 'replaced');
    // Task K8: replaceSourceEverywhere replaces on the holder as replaceSource; the host's batch removes the caster's effect of that
    // key and source from every other character (AutomationBatch.removeCasterEffects, v1 exclusiveSource), which only the host knows.
    else if (effect.stacking === 'replaceSource' || effect.stacking === 'replaceSourceEverywhere')
      this.removeEffects(holder, list, other => other.key === effect.key && other.source === frame.source.key
        && !(other as { protected?: boolean }).protected
        && !(effect.stacking === 'replaceSourceEverywhere' && this.appliedEffects.has(other.id)), 'replaced');
    if (list.length >= MAX_RUNTIME_ITEMS) this.fail(frame, path, 'limit', `A holder carries at most ${MAX_RUNTIME_ITEMS} effects`);
    const id = this.newId(frame, path);
    this.appliedEffects.add(id);
    list.push({ id, key: effect.key, source: frame.source.key, ...effect.group !== undefined && { group: effect.group },
      ...effect.tags !== undefined && { tags: [...effect.tags] }, ...Object.keys(bindings).length && { params: scalarParams(bindings) } });
    const { bindings: _unused, ...definition } = structuredClone(effect);
    // Task J5: the locked HP is evaluated as the effect is applied, and the instance carries the whole number.
    if (effect.lockedHp !== undefined) {
      const locked = this.number(frame, effect.lockedHp, `${path}/lockedHp`);
      if (!Number.isInteger(locked) || locked < 1 || locked > 1000) this.fail(frame, `${path}/lockedHp`, 'value', 'Locked HP is a whole number from 1 to 1000');
      definition.lockedHp = locked;
    }
    // Task I7: an effect with bindings carries its text with the placeholders filled from them (validated as scalars); task Z3: its
    // name and its own rules' labels and descriptions too.
    if (effect.bindings !== undefined) fillBoundTexts(definition, bindings);
    this.emit({ type: 'applyEffect', holder, id, source: frame.source.key, effect: definition as unknown as JsonValue, params: bindings });
    return new EffectRef(holder, id, effect.key);
  }

  private async applyEffect(frame: Frame, step: Extract<Step, { type: 'applyEffect' }>, path: string): Promise<EffectRef> {
    let holder = this.ctx.actor;
    if (step.target) {
      const target = this.value(frame, step.target, `${path}/target`);
      if (target instanceof ActorRef) holder = this.actorSnapshot(frame, target.id, `${path}/target`).id;
      else if (target instanceof EntityRef) {
        this.at(frame, `${path}/target`, () => this.entity(target));
        holder = `entity:${target.source}/${target.id}`;
      } else this.fail(frame, `${path}/target`, 'type', `Expected an actor or entity, got ${describe(target)}`);
    }
    return this.apply(frame, step.effect, holder, `${path}/effect`);
  }

  private async removeEffect(frame: Frame, step: Extract<Step, { type: 'removeEffect' }>, path: string): Promise<undefined> {
    // Task Z3: the running effect instance itself (an effect's own rule), not every effect of its key; nothing when it already ended.
    if (step.self) {
      if (frame.source.kind !== 'effect' || !frame.source.key.startsWith('effect:'))
        this.fail(frame, `${path}/self`, 'context', 'Only an effect\'s own rules can end the effect itself');
      const id = frame.source.key.slice('effect:'.length);
      this.removeEffects(this.ctx.actor, this.effectsOf(frame, this.ctx.actor, path), effect => effect.id === id
        && !(effect as { protected?: boolean }).protected, 'removed');
      return undefined;
    }
    const target = step.target ? this.value(frame, step.target, `${path}/target`, 'actor') as ActorRef : new ActorRef(this.ctx.actor);
    // A protected (DM-managed) effect is kept, as v1's removeEffects skips it and the host refuses to remove it.
    this.removeEffects(target.id, this.effectsOf(frame, target.id, `${path}/target`), effect => effect.key === step.key
      && !(effect as { protected?: boolean }).protected && (!step.fromSource || effect.source === frame.source.key), 'removed');
    return undefined;
  }

  private stats(frame: Frame, stats: Record<string, NumberValue>, path: string): Record<string, number> {
    const out: Record<string, number> = {};
    for (const [key, value] of Object.entries(stats)) {
      if (!STAT_KEY.test(key)) this.fail(frame, `${path}/${key}`, 'value', `"${key}" is not a valid stat name`);
      out[key] = this.number(frame, value, `${path}/${key}`);
    }
    return out;
  }

  /**
   * Task J0: the entity pools of the active sources, as v1 `summonCircles` finds them: the first source that counts entities in a
   * pool names them, a pool no active source defines is skipped, and pools follow v1's resource order. `room` is the group limit
   * (v1 `summonLimits`) of the first pool whose resource declares a `groupMax`.
   */
  entityPools(from: RuntimeSource): { pools: (SummonPool & { source: RuntimeSource; resource: string })[];
    total: number | null; held: number; room: number | null } {
    const sources = this.poolSources(from);
    const members = groupMembers(sources, this.ctx.legacyResources);
    const stored = (this.evaluationState ?? this.staged).pools ?? {};
    const found = new Map<string, SummonPool & { source: RuntimeSource; resource: string; rank: number;
      group?: { source: RuntimeSource; resource: string; name: string; key?: string } }>();
    sources.forEach((source, index) => {
      if (source.inactive) return;
      const declared = declarationsOf(source.automation);
      for (const step of entityPoolSteps(source.automation)) {
        const own = declared.resources.get(step.resource)?.step;
        const pool = own ? own.pool : declared.bindings.get(step.resource)?.step.pool;
        let id: string, label: string, held: number, max: number | undefined, rank: number;
        let group: { source: RuntimeSource; resource: string; name: string; key?: string } | undefined;
        if (pool !== undefined) {
          const { key, definition } = this.resolve(source, pool);
          if (!definition || found.has(`pool:${key}`)) continue;
          const defined = declarationsOf(definition.source.automation).resources.get(definition.resource)!.step;
          id = `pool:${key}`; label = defined.label;
          held = stored[key] ?? this.initialValue(definition.source, definition.resource);
          max = this.resourceMax(definition.source, definition.resource);
          rank = members.get(key)?.rank ?? Number.MAX_SAFE_INTEGER;
          if (defined.group !== undefined && defined.groupMax !== undefined)
            group = { source: definition.source, resource: definition.resource, name: defined.group, key };
        } else if (own) {
          id = `local:${source.key}/${step.resource}`;
          if (found.has(id)) continue;
          label = own.label; held = this.resourceValue(source, step.resource); max = this.resourceMax(source, step.resource);
          rank = (source.poolOrder ?? index) * MAX_STATE_ITEMS + [...declared.resources.keys()].indexOf(step.resource);
          if (own.group !== undefined && own.groupMax !== undefined) group = { source, resource: step.resource, name: own.group };
        } else continue;
        found.set(id, { id, name: step.name, label, held, space: Math.max(0, (max ?? Infinity) - held), source, resource: step.resource, rank, group });
      }
    });
    const pools = [...found.values()].sort((a, b) => a.rank - b.rank);
    const first = pools.find(pool => pool.group);
    if (!first) return { pools, total: null, held: 0, room: null };
    const { source, resource, name, key } = first.group!;
    const total = Math.max(0, Math.floor(this.groupMax(source, resource)));
    let held = 0;
    // v1 counts every resource of the group by its stored value (absent is 0).
    if (key !== undefined) { for (const [other, member] of members) if (member.group === name) held += stored[other] ?? 0; }
    else for (const [other, entry] of declarationsOf(source.automation).resources)
      if (entry.step.pool === undefined && entry.step.group === name) held += this.resourceValue(source, other);
    return { pools, total, held, room: Math.max(0, total - held) };
  }

  /** Starts a part of the run that runs as `source` (see `RunSegment`); the run's own source ends the part. */
  private switchSegment(source: string, main: string): void {
    const current = this.segment ?? { source: main, start: 0 };
    if (current.source === source) return;
    this.segments.push({ source: current.source, operations: this.operations.length - current.start, state: structuredClone(this.staged) });
    this.segment = { source, start: this.operations.length };
  }

  /** The run's parts by source (task J0), or undefined when it ran as its own source only. */
  runSegments(main: string): RunSegment[] | undefined {
    if (!this.segment) return undefined;
    const parts = [...this.segments, { source: this.segment.source, operations: this.operations.length - this.segment.start, state: this.staged }];
    // Parts without operations change nothing; consecutive parts of one source are one part.
    const merged: RunSegment[] = [];
    for (const part of parts) {
      if (!part.operations) { if (merged.length) merged[merged.length - 1].state = part.state; continue; }
      const last = merged[merged.length - 1];
      if (last?.source === part.source) { last.operations += part.operations; last.state = part.state; }
      else merged.push({ ...part });
    }
    return merged.length > 1 || merged[0]?.source !== main ? merged : undefined;
  }

  /**
   * Task J1: the forms of `group` the character's active sources declare, in source order (v1 `beastformCatalog` reads every
   * feature's `beastforms`); the running source counts even when the caller did not list it.
   */
  private declaredForms(from: RuntimeSource, group: string): FormStep[] {
    return this.poolSources(from).filter(source => !source.inactive || source.key === from.key)
      .flatMap(source => formSteps(source.automation, 'form').filter(step => step.group === group));
  }

  /** Task J1: the name of the first active source whose `formWaiver` of `group` lists `form` (v1 `freeBeastformItem`). */
  private formWaiver(from: RuntimeSource, group: string, form: string): string | undefined {
    return this.poolSources(from).find(source => !source.inactive
      && formSteps(source.automation, 'formWaiver').some(step => step.group === group && step.forms.includes(form)))?.name;
  }

  /**
   * Task J1: v1's Beastform, Evolution and assume-Beastform actions (druid.ts `transformBeastform`, `assumeBeastform`). The player
   * picks a form (unless the step fixes one), the run pays the step's Stress (none while a waiver covers the form) plus a hybrid's
   * own, applies the composed form effect (its group replaces the previous form) and reports v1's lines.
   */
  private async transform(frame: Frame, step: Extract<Step, { type: 'transform' }>, path: string): Promise<undefined> {
    const actor = this.actorSnapshot(frame, this.ctx.actor, path);
    const { label, group } = step;
    let catalog: FormStep[];
    if (step.catalog) {
      if (!this.ctx.catalogForms) return this.fail(frame, path, 'unavailable', `The class catalog's ${label} forms are not available here`);
      const served = await this.ctx.catalogForms(group);
      catalog = structuredClone([...served]).filter(form => form.group === group);
    } else catalog = structuredClone(this.declaredForms(frame.source, group));
    let choice: TransformChoice;
    if (step.form !== undefined) {
      const fixed = catalog.find(form => form.name === step.form);
      if (!fixed || fixed.evolved || fixed.hybrid)
        this.fail(frame, `${path}/form`, 'unavailable', step.catalog ? `The class catalog has no ${step.form} ${label}.` : `No ${step.form} ${label} is available.`);
      choice = { form: step.form };
    } else {
      const request: TransformRequest = { prompt: this.promptLabel(frame), label, evolution: !!step.evolution, tier: actor.tier,
        forms: structuredClone(catalog) };
      const answer = await this.answer(path, this.provider(frame, 'transform', path)(request));
      if (typeof answer !== 'object' || answer === null || Array.isArray(answer) || typeof (answer as { form?: unknown }).form !== 'string')
        return this.fail(frame, path, 'interaction', `Expected a ${label} choice`);
      choice = structuredClone(answer) as TransformChoice;
    }
    let composed: ReturnType<typeof composeForm>;
    try {
      composed = composeForm(catalog, choice, { group, label, tier: actor.tier, anyTier: step.form !== undefined,
        evolution: !!step.evolution, duration: step.duration });
    } catch (error) {
      return this.fail(frame, path, 'interaction', error instanceof Error ? error.message : String(error));
    }
    // v1 waives the Beastform action's own Stress for a covered form; Evolution and a fixed form pay their costs as declared.
    const waiver = step.evolution || step.form !== undefined ? undefined : this.formWaiver(frame.source, group, choice.form);
    const stress = (waiver ? 0 : step.stress ?? 0) + composed.stress;
    if (stress > 0) await this.spend(frame, { type: 'spend', resource: { track: 'stress' }, amount: stress }, path);
    this.apply(frame, composed.effect, this.ctx.actor, `${path}/form`);
    const lines = [...waiver ? [`${waiver}: no Stress marked for this ${label}.`] : [],
      transformedLine(composed.effect, label, { ...step.form !== undefined && { fixed: step.form, duration: step.duration },
        ...step.evolution && { trait: choice.trait } })];
    for (const text of lines) {
      this.reports.push(text);
      this.emit({ type: 'report', source: frame.source.key, text });
    }
    return undefined;
  }

  private async summonEntities(frame: Frame, step: Extract<Step, { type: 'summonEntities' }>, path: string): Promise<undefined> {
    if (this.requestedRoll) this.fail(frame, path, 'context', SUMMON_REQUESTED_ROLL);
    const perAction = Math.max(0, Math.floor(this.number(frame, step.count, `${path}/count`)));
    const { pools, total, held, room } = this.at(frame, path, () => this.entityPools(frame.source));
    // v1 actionBlocker: "Your Entity limit is reached" when the group is full or no pool has room.
    if (room !== null && room <= 0 || !pools.some(pool => pool.space > 0))
      this.fail(frame, path, 'unavailable', formatText(stepText(step, 'unavailable'), { source: frame.source.name }));
    const request: SummonRequest = { prompt: this.promptLabel(frame),
      pools: pools.map(({ id, name, label, held: count, space }) => ({ id, name, label, held: count, space })), perAction, total, held, room };
    const answer = await this.answer(path, this.provider(frame, 'summonEntities', path)(request));
    if (typeof answer !== 'object' || answer === null || Array.isArray(answer))
      this.fail(frame, path, 'interaction', 'Expected a number of entities per pool');
    const additions = answer as Readonly<Record<string, number>>;
    const problem = summonProblem(request, additions);
    if (problem) this.fail(frame, path, 'interaction', problem);
    const picked = pools.filter(pool => (additions[pool.id] ?? 0) !== 0);
    if (!picked.length) this.fail(frame, path, 'interaction', 'Choose at least one Entity to summon.');
    const main = frame.source.key;
    for (const pool of picked) {
      const count = additions[pool.id];
      // The pool's source adds them (it can change the resource) and reacts to them, as its own part of the run.
      this.switchSegment(pool.source.key, main);
      const own = { ...this.frame(pool.source, frame.trigger), rule: frame.rule };
      await this.change(own, { type: 'change', resource: { resource: pool.resource }, operation: 'gain', amount: count }, path);
      this.emit({ type: 'summonEntities', source: pool.source.key, name: pool.name, label: pool.label, count });
      const event: RuntimeEvent = { entities: { resource: pool.resource, count } };
      for (const [index, item] of pool.source.automation.rules.entries()) {
        if (item.trigger.type !== 'event' || item.trigger.event !== 'entities.summoned') continue;
        const at = `/rules/${index}`;
        const scope = this.at(own, `${at}/trigger`, () => eventValue(item.trigger, event));
        const reacting = { ...this.frame(pool.source, item.trigger, scope), rule: item.id };
        if (item.condition !== undefined && !this.boolean(reacting, item.condition, `${at}/condition`)) continue;
        await this.steps(reacting, item.steps, `${at}/steps`);
      }
    }
    this.switchSegment(main, main);
    return undefined;
  }

  private async createEntity(frame: Frame, step: Extract<Step, { type: 'createEntity' }>, path: string): Promise<EntityRef> {
    if (!isLocalId(step.kind)) this.fail(frame, `${path}/kind`, 'value', `"${step.kind}" is not a valid entity kind`);
    const name = typeof step.name === 'string' ? step.name.trim() : '';
    if (!name || name.length > MAX_ENTITY_NAME) this.fail(frame, `${path}/name`, 'value', `Entity names are 1-${MAX_ENTITY_NAME} characters`);
    const stats = this.stats(frame, step.stats, `${path}/stats`);
    if (Object.keys(stats).length > MAX_ENTITY_STATS) this.fail(frame, `${path}/stats`, 'limit', `Entities hold at most ${MAX_ENTITY_STATS} stats`);
    const state = this.sourceRecord(frame.source, frame, path);
    const entities = state.entities ?? [];
    if (entities.length >= MAX_STATE_ITEMS) this.fail(frame, path, 'limit', `A source holds at most ${MAX_STATE_ITEMS} entities`);
    const prefix = `${step.kind}-`;
    const next = 1 + entities.reduce((highest, entity) => {
      const suffix = entity.id.startsWith(prefix) ? entity.id.slice(prefix.length) : '';
      return /^\d{1,15}$/.test(suffix) ? Math.max(highest, Number(suffix)) : highest;
    }, 0);
    const id = `${prefix}${next}`;
    if (!isLocalId(id)) this.fail(frame, `${path}/kind`, 'value', `The entity ID "${id}" is too long; use a shorter kind`);
    entities.push({ id, kind: step.kind, name, stats });
    state.entities = entities;
    this.emit({ type: 'createEntity', source: frame.source.key, id, kind: step.kind, name, stats });
    return new EntityRef(frame.source.key, id);
  }

  private owned(frame: Frame, value: Value, path: string): { entity: EntityState; source: RuntimeSource } {
    const ref = this.value(frame, value, path, 'entity') as EntityRef;
    const entity = this.at(frame, path, () => this.entity(ref));
    const source = this.sourceOf(frame, ref.source, path);
    this.sourceRecord(source, frame, path);
    return { entity, source };
  }

  private async updateEntity(frame: Frame, step: Extract<Step, { type: 'updateEntity' }>, path: string): Promise<undefined> {
    const { entity, source } = this.owned(frame, step.entity, `${path}/entity`);
    const changes = this.stats(frame, step.stats, `${path}/stats`);
    const stats = { ...entity.stats };
    for (const [key, value] of Object.entries(changes)) {
      if (step.operation === 'add') {
        if (!Object.hasOwn(stats, key)) this.fail(frame, `${path}/stats/${key}`, 'reference', `Entity "${entity.id}" has no stat "${key}"`);
        stats[key] += value;
        if (!Number.isFinite(stats[key])) this.fail(frame, `${path}/stats/${key}`, 'number', 'Calculation produced a nonfinite number');
      } else stats[key] = value;
    }
    if (Object.keys(stats).length > MAX_ENTITY_STATS) this.fail(frame, `${path}/stats`, 'limit', `Entities hold at most ${MAX_ENTITY_STATS} stats`);
    entity.stats = stats;
    this.emit({ type: 'updateEntity', source: source.key, id: entity.id, operation: step.operation, stats });
    return undefined;
  }

  private async removeEntity(frame: Frame, step: Extract<Step, { type: 'removeEntity' }>, path: string): Promise<undefined> {
    const { entity, source } = this.owned(frame, step.entity, `${path}/entity`);
    const state = this.staged.sources[source.key];
    state.entities = state.entities!.filter(other => other !== entity);
    const holder = `entity:${source.key}/${entity.id}`;
    const effects = this.entityEffects.get(holder);
    if (effects) this.removeEffects(holder, effects, () => true, 'holder removed');
    this.emit({ type: 'removeEntity', source: source.key, id: entity.id });
    return undefined;
  }

  private dropMode(frame: Frame, group: string, path: string): void {
    const current = this.staged.sources[frame.source.key]?.modes?.[group];
    if (!current?.effect) return;
    const effectId = current.effect;
    this.removeEffects(this.ctx.actor, this.effectsOf(frame, this.ctx.actor, path), effect =>
      effect.id === effectId, 'mode changed');
  }

  private async setMode(frame: Frame, step: Extract<Step, { type: 'setMode' }>, path: string): Promise<undefined> {
    if (!frame.declared?.modes.has(step.group)) this.fail(frame, `${path}/group`, 'reference', `This source has no mode group "${step.group}"`);
    if (!isLocalId(step.group)) this.fail(frame, `${path}/group`, 'value', `"${step.group}" is not a valid mode group`);
    if (!isLocalId(step.mode)) this.fail(frame, `${path}/mode`, 'value', `"${step.mode}" is not a valid mode ID`);
    this.dropMode(frame, step.group, path);
    const effect = this.apply(frame, step.effect, this.ctx.actor, `${path}/effect`);
    this.writeSlot(frame.source, frame, path, 'modes', step.group, { mode: step.mode, effect: effect.id });
    this.emit({ type: 'setMode', source: frame.source.key, group: step.group, mode: step.mode, effect: effect.id });
    return undefined;
  }

  private async clearMode(frame: Frame, step: Extract<Step, { type: 'clearMode' }>, path: string): Promise<undefined> {
    if (!frame.declared?.modes.has(step.group)) this.fail(frame, `${path}/group`, 'reference', `This source has no mode group "${step.group}"`);
    const modes = this.staged.sources[frame.source.key]?.modes;
    if (!modes || !Object.hasOwn(modes, step.group)) return undefined;
    this.dropMode(frame, step.group, path);
    this.sourceRecord(frame.source, frame, path);
    delete modes[step.group];
    this.emit({ type: 'clearMode', source: frame.source.key, group: step.group });
    return undefined;
  }

  /** The text a report step adds (task L2a: also read by the damage resolution's consequence declarations). */
  reportText(frame: Frame, step: Extract<Step, { type: 'report' }>, path: string): string {
    return this.formatted(frame, step.text, step.values, path);
  }

  private async report(frame: Frame, step: Extract<Step, { type: 'report' }>, path: string): Promise<undefined> {
    const filled: Record<string, string> = {};
    const text = this.formatted(frame, step.text, step.values, path, 'text', [], filled);
    this.reports.push(text);
    // Task TX4: a value that states a change of another character's track (`results.<binding>` of that change) names the change on
    // the operation (`changes`: placeholder -> how many operations back), with the template and the values the text was filled
    // from, so the host restates the line with the amount it applied instead of matching the shown text.
    const changes: Record<string, number> = {};
    for (const [key, value] of Object.entries(step.values ?? {})) {
      const expr = typeof value === 'object' && value !== null && !Array.isArray(value) ? (value as { expr?: unknown }).expr : undefined;
      const binding = typeof expr === 'string' ? /^\s*results\.([A-Za-z_][A-Za-z0-9_]*)\s*$/.exec(expr)?.[1] : undefined;
      const at = binding === undefined || !frame.results.has(binding) ? undefined : frame.changeOps?.get(binding);
      if (at !== undefined) changes[key] = this.operations.length - at;
    }
    this.emit({ type: 'report', source: frame.source.key, text,
      ...Object.keys(changes).length && { template: step.text, values: filled, changes } });
    return undefined;
  }

  /**
   * `text` with its placeholders replaced by the evaluated `values` (a report's, and task I5's chat-roll consequence and countdown
   * name); `keep` names placeholders left for a later formatter (the host's `{result}`).
   */
  private formatted(frame: Frame, template: string, stepValues: Record<string, Value> | undefined, path: string,
    textField = 'text', keep: readonly string[] = [], values: Record<string, string> = {}): string {
    for (const [key, value] of Object.entries(stepValues ?? {})) {
      const result = this.value(frame, value, `${path}/values/${key}`);
      const scalar = (item: RuntimeValue) => typeof item === 'number' || typeof item === 'string' || typeof item === 'boolean';
      // An array of scalars is listed as its items joined by ", " (for example the faces of a roll).
      if (Array.isArray(result) && result.every(scalar)) { values[key] = result.map(String).join(', '); continue; }
      if (!scalar(result))
        this.fail(frame, `${path}/values/${key}`, 'type', `Report values must be numbers, strings, booleans or arrays of them, got ${describe(result)}`);
      values[key] = String(result);
    }
    // Task L2b: `{source}` is the name of the rule's source in report text, unless the step gives a value of that name.
    if (textField === 'text' && !Object.hasOwn(values, 'source') && !keep.includes('source') && templatePlaceholders(template).includes('source'))
      values.source = frame.source.name;
    const missing = templatePlaceholders(template).find(name => !Object.hasOwn(values, name) && !keep.includes(name));
    if (missing !== undefined) this.fail(frame, `${path}/${textField}`, 'text', `Missing report value "{${missing}}"`);
    // A kept placeholder stays as written; every other one is replaced.
    return formatText(template, { ...values, ...Object.fromEntries(keep.map(name => [name, `{${name}}`])) });
  }

  /**
   * Task J3: the player picks a card to borrow; the run emits the closed operation naming the lending character, the card and its
   * level, which the host checks against its own data and answers with a copy of its catalog card. Binds `{name, level, from}`.
   */
  private async borrowCard(frame: Frame, step: Extract<Step, { type: 'borrowCard' }>, path: string): Promise<RuntimeRecord> {
    const answer = await this.answer(path, this.provider(frame, 'borrowCard', path)({ prompt: step.prompt, maxLevel: step.maxLevel }));
    const text = (value: unknown, limit: number): value is string => typeof value === 'string' && value.length >= 1 && value.length <= limit;
    if (typeof answer !== 'object' || answer === null || !text(answer.actor, 200) || !text(answer.from, 240) || !text(answer.name, 240)
        || !Number.isInteger(answer.level) || answer.level < 1 || answer.level > step.maxLevel)
      this.fail(frame, path, 'interaction', `Expected a card of level 1 to ${step.maxLevel} and the character that lends it`);
    this.emit({ type: 'borrowCard', source: frame.source.key, actor: answer.actor, card: answer.name, level: answer.level, maxLevel: step.maxLevel });
    return record({ name: answer.name, level: answer.level, from: answer.from });
  }

  /**
   * Task J4: a card moves between the loadout and the vault. The player's pick (a `choose` interaction over the cards the step
   * computes) or the source's own card is named in the emitted operation by name and position, which the host checks against the
   * saved sheet; the step binds the card that went to the vault.
   */
  private async moveCard(frame: Frame, step: Extract<Step, { type: 'moveCard' }>, path: string): Promise<RuntimeValue> {
    const zones = this.ctx.queries.cards?.({ key: frame.source.key, kind: frame.source.kind, name: frame.source.name });
    if (!zones) this.fail(frame, path, 'unavailable', 'The character\'s cards are not available to this workflow');
    const own = zones.loadout.findIndex(card => card.own);
    const summary = (card: { name: string; level: number; domain: string }) =>
      record({ name: card.name, level: card.level, domain: card.domain });
    const pick = async (cards: readonly { name: string; level: number; domain: string }[], eligible: (index: number) => boolean,
      prompt: string, empty: string): Promise<number> => {
      const options = cards.flatMap((card, index) => eligible(index)
        ? [{ id: String(index), label: `${card.name} (level ${card.level}, ${card.domain})` }] : []);
      if (!options.length) this.fail(frame, path, 'unavailable', empty);
      const answer = await this.answer(path, this.provider(frame, 'choose', path)({ prompt, options, min: 1, max: 1 }));
      return Number(this.selection(frame, answer, options.map(option => option.id), 1, 1, path)[0]);
    };
    if (step.operation === 'swap') {
      if (zones.fixed) this.fail(frame, path, 'unavailable', sharedText('blocked.loadoutFixed'));
      if (own < 0) this.fail(frame, path, 'reference', 'This card is no longer in your active loadout.');
      const take = await pick(zones.vault, index => !zones.vault[index].permanent, step.prompt!, sharedText('blocked.vaultEmpty'));
      const out = zones.loadout[own];
      this.emit({ type: 'moveCard', source: frame.source.key, operation: 'swap', card: out.name, at: own,
        take: zones.vault[take].name, takeAt: take });
      return summary(out);
    }
    let index = own;
    if (step.prompt !== undefined) {
      index = await pick(zones.loadout, () => true, step.prompt, 'No cards in your active loadout.');
    } else if (own < 0) this.fail(frame, path, 'reference', 'This card is no longer in your active loadout.');
    const card = zones.loadout[index];
    this.emit({ type: 'moveCard', source: frame.source.key, operation: 'vault', card: card.name, at: index,
      ...step.prompt === undefined && { own: true }, ...step.permanent && { permanent: true }, ...step.locked && { locked: true } });
    return summary(card);
  }

  /**
   * Task I6: the core-owned ancestry replacement (v1 `replaceAncestry`). The served catalog must offer the feature for the ancestry
   * (`ancestryFeatures`, v1's "Choose a valid ancestry and feature."); the operation also names the ancestry and the kept feature the
   * character had (`from`), which the host checks against the saved sheet before it replaces the heritage rows. Once per run.
   */
  private async replaceAncestry(frame: Frame, step: Extract<Step, { type: 'replaceAncestry' }>, path: string): Promise<undefined> {
    const ancestry = this.value(frame, step.ancestry, `${path}/ancestry`, 'string') as string;
    const feature = this.value(frame, step.feature, `${path}/feature`, 'string') as string;
    const features = this.ctx.queries.ancestryFeatures?.(ancestry);
    if (!features) this.fail(frame, path, 'unavailable', 'The ancestry catalog is not available to this workflow');
    if (!features.includes(feature)) this.fail(frame, path, 'value', 'Choose a valid ancestry and feature.');
    if (this.operations.some(op => op.type === 'replaceAncestry')) this.fail(frame, path, 'context', 'A workflow replaces the ancestry once');
    const c = this.ctx.character;
    this.emit({ type: 'replaceAncestry', source: frame.source.key, ancestry, feature,
      from: { ancestry: characterAncestry(c), ...c.ancestryFeature !== undefined && { feature: c.ancestryFeature } } });
    return undefined;
  }

  /**
   * Task Z2 (v1 `refreshUses`): clears every spent use of the periods `through` names on every other source of the acting character
   * (v2 counters and the legacy mirrors of v1's `usage`), as v1 refreshes them; the host applies the same reset to the saved sheet
   * (`AutomationBatch`, `SavedAutomationState.resetCounters` and the `usage` map). The operation carries how many spent uses the run
   * refreshed, for its report line.
   */
  private async refreshUses(frame: Frame, step: Extract<Step, { type: 'refreshUses' }>): Promise<undefined> {
    const periods = new Set<string>(REFRESH_PERIODS[step.through]);
    let refreshed = 0;
    for (const [key, record] of Object.entries(this.staged.sources)) {
      if (key === frame.source.key || !record?.counters) continue;
      const kept = Object.fromEntries(Object.entries(record.counters).filter(([, counter]) => {
        if (!periods.has(counter.per)) return true;
        if (counter.used > 0) refreshed++;
        return false;
      }));
      if (Object.keys(kept).length === Object.keys(record.counters).length) continue;
      const { counters: _old, ...rest } = record;
      this.staged.sources[key] = Object.keys(kept).length ? { ...rest, counters: kept } : rest;
    }
    this.emit({ type: 'refreshUses', source: frame.source.key, through: step.through, refreshed });
    return undefined;
  }

  /**
   * Task Z5 (v1 Invigoration's restore): offers the spent limited uses of every character the run knows with a host-linked
   * listing (`ActorSnapshot.spentUses`: the acting character first, then the others), lets the player pick one and restores it on
   * the staged listing. Emits `{type: "restoreUse", source, holder, key, used, name}`, `used` being the uses spent as listed (the
   * host refuses the restore when the live sheet no longer shows them, 409). Fails when no use is spent (v1's message).
   */
  private async restoreUse(frame: Frame, step: Extract<Step, { type: 'restoreUse' }>, path: string): Promise<undefined> {
    const options: { id: string; label: string }[] = [];
    const found = new Map<string, { actor: ActorSnapshot; use: SpentUse }>();
    const actors = Object.values(this.staged.actors).filter(actor => !actor.sheetless)
      .sort((a, b) => Number(b.id === this.ctx.actor) - Number(a.id === this.ctx.actor));
    for (const actor of actors) for (const use of actor.spentUses ?? []) {
      if (use.used < 1) continue;
      const id = `${actor.id}|${use.key}`;
      if (found.has(id)) continue;
      found.set(id, { actor, use });
      options.push({ id, label: `${actor.name}: ${use.name} (${use.used}/${use.max} used, ${use.per})` });
    }
    if (!options.length) this.fail(frame, path, 'choice', sharedText('blocked.restoreUse.none'));
    const answer = await this.answer(path, this.provider(frame, 'choose', path)({ prompt: step.prompt, options, min: 1, max: 1 }));
    const [id] = this.selection(frame, answer, options.map(option => option.id), 1, 1, path);
    const { actor, use } = found.get(id)!;
    this.emit({ type: 'restoreUse', source: frame.source.key, holder: actor.id, key: use.key, used: use.used, name: use.name,
      actorName: actor.name });
    // A later step of the run reads the listing as this restore left it.
    this.staged.actors[actor.id] = { ...actor, spentUses: (actor.spentUses ?? []).map(item => item === use ? { ...item, used: item.used - 1 } : item) };
    return undefined;
  }

  /**
   * Task Z2 (v1 `restReroll`): rolls the rest report's die (`event.rest.die`, a dice text `NdS` with an optional `+N` or `-N`) again
   * and keeps the higher total. The sheet rolls it, as every v2 die; the host applies the kept value to the stored report and the
   * track the die cleared when the run commits, and refuses a die already rerolled or no longer showing `previous` (409).
   */
  private async rerollRestDie(frame: Frame, path: string): Promise<undefined> {
    const event = frame.event;
    const rest = event !== undefined && isRecord(event) ? event.rest : undefined;
    const die = rest !== undefined && isRecord(rest) ? rest.die : undefined;
    if (die === undefined || !isRecord(die)) return this.fail(frame, path, 'context', 'rerollRestDie needs the rest report die of its event');
    const expression = String(die.expression);
    const match = /^(\d*)d(\d+)(?:([+-])(\d+))?$/i.exec(expression.replace(/\s/g, ''));
    const count = match ? Number(match[1] || 1) : 0;
    const sides = match ? Number(match[2]) : 0;
    if (!match || count < 1 || count > 100 || sides < 2 || sides > 1000)
      this.fail(frame, path, 'value', `A rest die is 1-100 dice of 2-1000 sides, not "${expression}"`);
    const bonus = match![3] === undefined ? 0 : Number(`${match![3]}${match![4]}`);
    const faces = Array.from({ length: count }, () => (this.ctx.rollDie ?? cryptoDie)(sides));
    const rolled = faces.reduce((sum, face) => sum + face, bonus);
    const previous = Number(die.value);
    this.emit({ type: 'rerollRestDie', source: frame.source.key, die: Number(die.index), expression, previous, rolled,
      kept: Math.max(previous, rolled) });
    return undefined;
  }

  /** Task I5: a GM countdown of the session, started by the host when the run commits. */
  private async startCountdown(frame: Frame, step: Extract<Step, { type: 'startCountdown' }>, path: string): Promise<undefined> {
    const start = this.integer(frame, step.start, `${path}/start`, 1, 100);
    const name = this.formatted(frame, step.name, step.values, path, 'name').trim().slice(0, 100);
    if (!name) this.fail(frame, `${path}/name`, 'value', 'A countdown needs a name');
    this.emit({ type: 'startCountdown', source: frame.source.key, name, start });
    return undefined;
  }
}

// ---- triggers and events ----

/** Converts event JSON to typed runtime values, rejecting missing, extra or mistyped fields. */
function fromJson(value: unknown, type: ValueType, where: string): RuntimeValue {
  if (type === 'roll') return new RollRef('event-roll', checkRollData(value, where));
  if (typeof type === 'object' && 'object' in type) {
    if (typeof value !== 'object' || value === null || Array.isArray(value)) throw new EvaluationError('value', `${where}: expected an object`);
    const fields = value as Record<string, unknown>;
    const extra = Object.keys(fields).find(key => !Object.hasOwn(type.object, key));
    if (extra !== undefined) throw new EvaluationError('value', `${where}: unknown field "${extra}"`);
    return record(Object.fromEntries(Object.entries(type.object).map(([key, child]) => {
      if (!Object.hasOwn(fields, key)) throw new EvaluationError('value', `${where}: missing field "${key}"`);
      return [key, fromJson(fields[key], child, `${where}.${key}`)];
    })));
  }
  return adapt(value as RuntimeValue, type, where);
}

/** Task L3: the scalar values of evaluated effect bindings, as a held instance's `params` (`effectParam`). */
function scalarParams(values: Readonly<Record<string, unknown>>): Record<string, number | string | boolean> {
  return Object.fromEntries(Object.entries(values).filter(([, value]) => typeof value === 'number' && Number.isFinite(value)
    || typeof value === 'string' || typeof value === 'boolean')) as Record<string, number | string | boolean>;
}

/** The typed `event` scope of a rule, or undefined when the trigger has none. */
export function eventValue(trigger: Trigger, event: RuntimeEvent | undefined): RuntimeValue | undefined {
  if (trigger.type === 'roll') {
    if (!event || !Object.hasOwn(event, 'roll')) throw new EvaluationError('value', 'Roll rules require event data {roll}');
    const extra = Object.keys(event).find(key => key !== 'roll');
    if (extra !== undefined) throw new EvaluationError('value', `Event: unknown field "${extra}"`);
    return record({ roll: trigger.phase === 'before' ? rollContextRecord(checkRollContext(event.roll, 'event.roll'))
      : new RollRef('event-roll', checkRollData(event.roll, 'event.roll')) });
  }
  // Task G3c: a claim rule reads the inviting character (`event.claim.source`) when the claimant's sheet names it; no event data
  // leaves the scope without `event`, so a rule that reads it fails with a reference error.
  if (trigger.type === 'claim' && event !== undefined) {
    const extra = Object.keys(event).find(key => key !== 'source');
    if (extra !== undefined) throw new EvaluationError('value', `Event: unknown field "${extra}"`);
    if (typeof event.source !== 'string' || !event.source) throw new EvaluationError('value', 'Event: claim source must be an actor ID');
    return record({ claim: record({ source: new ActorRef(event.source) }) });
  }
  const type = trigger.type === 'event' ? eventScope(trigger.event) : undefined;
  if (!type) {
    if (event !== undefined && Object.keys(event).length)
      throw new EvaluationError('value', `This ${trigger.type === 'event' ? `"${trigger.event}" event` : `${trigger.type} rule`} takes no event data`);
    return undefined;
  }
  return fromJson(event ?? {}, type, 'event');
}

export interface RollMeta {
  /** Actor who makes the roll. */
  actor: string;
  /** Weapon used, when the roll is a weapon attack or weapon damage roll. */
  weapon?: { slot: 'primary' | 'secondary'; source?: string };
  /**
   * Task K8: the roll was posted by another player than the one the holder belongs to (audience `otherPlayer`). The sheet sets it
   * from the message's `fromId` and the viewing player; absent, no `otherPlayer` rule matches.
   */
  otherPlayer?: boolean;
}

/** Whether a roll trigger applies to a roll made by `meta.actor`, for a source held by `holder`. */
export function rollMatches(trigger: Trigger, roll: Pick<RollContextData, 'kind' | 'tags'>, meta: RollMeta, holder: string, sourceKey: string): boolean {
  if (trigger.type !== 'roll') return false;
  const tags = roll.tags;
  const on = trigger.on;
  const target = on === 'any' ? true
    : on === 'duality' ? roll.kind === 'action' || roll.kind === 'reaction'
    : on === 'trait' ? tags.some(tag => tag.startsWith('trait:'))
    : on === 'action' || on === 'reaction' || on === 'damage' ? roll.kind === on
    : on === 'attack' || on === 'spellcast' ? tags.includes(on)
    : on.startsWith('source:') ? tags.includes(on.slice('source:'.length)) || tags.includes(on)
    : tags.includes(on);
  if (!target) return false;
  const audience = trigger.audience ?? 'self';
  if (audience === 'self' && meta.actor !== holder || audience === 'ally' && meta.actor === holder) return false;
  if (audience === 'otherPlayer' && (meta.actor === holder || meta.otherPlayer !== true)) return false;
  switch (trigger.scope ?? 'any') {
    case 'any': return true;
    case 'anyWeapon': return meta.weapon !== undefined;
    case 'primaryWeapon': return meta.weapon?.slot === 'primary';
    case 'secondaryWeapon': return meta.weapon?.slot === 'secondary';
    case 'sourceWeapon': return meta.weapon?.source === sourceKey;
  }
}

/** Rules of a source triggered by a core event. */
export function eventRules(source: RuntimeSource, event: string): Rule[] {
  return source.automation.rules.filter(rule => rule.trigger.type === 'event' && rule.trigger.event === event);
}

function diagnosticOf(error: unknown, source: RuntimeSource | undefined): RuntimeDiagnostic {
  if (error instanceof RuntimeFailure)
    return { path: error.path, code: error.code, message: error.detail, ...source && { source: source.key },
      ...error.calls.length && { calls: [...error.calls] }, ...error.amount !== undefined && { amount: error.amount } };
  if (error instanceof EvaluationError) return { path: '', code: error.code, message: error.message, ...source && { source: source.key } };
  throw error;
}

function findRule(source: RuntimeSource, ruleId: string): { rule: Rule; path: string } | undefined {
  const index = source.automation.rules.findIndex(rule => rule.id === ruleId);
  return index < 0 ? undefined : { rule: source.automation.rules[index], path: `/rules/${index}` };
}

/**
 * Runs one rule in a staged transaction. Checks the event data and condition, then executes the steps in order.
 * Only a completed run returns state; skipped, cancelled and failed runs leave nothing to commit.
 */
export async function runRule(ctx: RuntimeContext, source: RuntimeSource, ruleId: string,
  event?: RuntimeEvent): Promise<RuntimeResult> {
  try {
    const found = findRule(source, ruleId);
    if (!found) return { status: 'failed', diagnostics: [{ path: '/rules', code: 'reference', source: source.key,
      message: `"${source.name}" has no rule "${ruleId}"` }] };
    const { rule, path } = found;
    const exec = new Execution(ctx);
    const initial = exec.frame(source, rule.trigger);
    const scope = exec.at(initial, `${path}/trigger`, () => eventValue(rule.trigger, event));
    const frame = exec.frame(source, rule.trigger, scope);
    frame.rule = rule.id;
    if (rule.condition !== undefined && !exec.boolean(frame, rule.condition, `${path}/condition`))
      return { status: 'skipped', reason: 'The rule condition is false' };
    // v1 blocks every action of an inventory row with none left ("None left"); the host keeps no quantity-0 consumable either.
    if (rule.trigger.type === 'action' && source.inventory === true && exec.staged.quantities[source.key] === 0)
      return { status: 'failed', diagnostics: [{ path: `${path}/trigger`, code: 'unavailable', source: source.key, message: sharedText('blocked.noneLeft') }] };
    await exec.steps(frame, rule.steps, `${path}/steps`);
    const segments = exec.runSegments(source.key);
    // Task K9: a claim limit from the run (v1 `benefitsPerAmount`), a whole number from 0 (no claim) to 100.
    let inviteMaxClaims: number | undefined;
    if (rule.invite !== undefined && typeof rule.invite.maxClaims === 'object') {
      const at = `${path}/invite/maxClaims`;
      inviteMaxClaims = exec.number(frame, rule.invite.maxClaims, at);
      if (!Number.isInteger(inviteMaxClaims) || inviteMaxClaims < 0 || inviteMaxClaims > 100)
        exec.fail(frame, at, 'value', `The claim limit must be a whole number from 0 to 100, not ${inviteMaxClaims}`);
    }
    return { status: 'completed', state: exec.staged, operations: exec.operations, reports: exec.reports,
      results: Object.fromEntries([...frame.results].map(([key, value]) => [key, toJson(value)])), ...segments && { segments },
      ...inviteMaxClaims !== undefined && { inviteMaxClaims } };
  } catch (error) {
    if (error instanceof Cancelled) return { status: 'cancelled', path: error.path };
    return { status: 'failed', diagnostics: [diagnosticOf(error, source)] };
  }
}

/** Evaluates a rule's condition without running it. Missing conditions are true. */
export function ruleCondition(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, event?: RuntimeEvent):
  { ok: true; value: boolean } | { ok: false; diagnostic: RuntimeDiagnostic } {
  try {
    const exec = new Execution(ctx);
    const index = source.automation.rules.indexOf(rule);
    const path = index < 0 ? '' : `/rules/${index}`;
    const scope = exec.at(exec.frame(source, rule.trigger), `${path}/trigger`, () => eventValue(rule.trigger, event));
    const frame = exec.frame(source, rule.trigger, scope);
    const condition = rule.trigger.type === 'watch' ? rule.trigger.condition : rule.condition;
    const at = rule.trigger.type === 'watch' ? `${path}/trigger/condition` : `${path}/condition`;
    return { ok: true, value: condition === undefined ? true : exec.boolean(frame, condition, at) };
  } catch (error) {
    return { ok: false, diagnostic: diagnosticOf(error, source) };
  }
}

/**
 * Task L1: synchronously evaluates one value of a rule (`value` at JSON Pointer `path` inside the source automation) in its
 * source's scope with the rule's event data, for code-owned pipelines that read a rule's steps as declarations (the damage
 * resolution reads `damage.before` rules this way). The caller's state is read directly and never changed.
 */
export function ruleValue(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, value: Value, path: string,
  type: 'number' | 'boolean' | 'string', event?: RuntimeEvent, results?: Readonly<Record<string, RuntimeValue>>):
  { ok: true; value: number | boolean | string } | { ok: false; diagnostic: RuntimeDiagnostic } {
  return ruleDeclaration(ctx, source, rule, event, results, (exec, frame) =>
    type === 'number' ? exec.number(frame, value as NumberValue, path)
      : type === 'string' ? exec.value(frame, value, path, 'string') as string : exec.boolean(frame, value, path));
}

/**
 * Public expression-evaluation API: evaluates a v2 value (a literal, an `{expr}` or a record of them) in the scope of `source` on
 * the sheet `ctx` describes, as a step of that source would, and returns it as JSON (handles are tagged identities). Synchronous and
 * read-only: nothing is staged or committed and no interaction runs. `trigger` and `event` give the scope of a rule (default: an
 * `action` trigger without event); `lets` are earlier `let` steps whose results the value may read. A value that cannot be
 * evaluated now returns the diagnostic.
 */
export function evaluateExpression(ctx: RuntimeContext, source: RuntimeSource, value: Value,
  options: { trigger?: Trigger; event?: RuntimeEvent; lets?: readonly Step[] } = {}):
  { ok: true; value: JsonValue } | { ok: false; diagnostic: RuntimeDiagnostic } {
  const rule: Rule = { id: '__evaluate', trigger: options.trigger ?? { type: 'action' }, steps: [] };
  return ruleDeclaration(ctx, source, rule, options.trigger ? options.event : undefined, undefined, (exec, frame) => {
    for (const [index, step] of (options.lets ?? []).entries())
      if (step.type === 'let') frame.results.set(step.as, exec.value(frame, step.value, `/lets/${index}/value`));
    return evaluateToJson(value, exec.env(frame));
  });
}

/**
 * Task L2a: for the same declaration readers, a rule's effect `bindings` (as JSON, as `applyEffect` stores them as the effect's
 * params) or a report text formatted from its values exactly as the `report` step formats it. `results` are the values earlier
 * declarations bound (`as`).
 */
export function ruleBindings(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, bindings: Readonly<Record<string, Value>>,
  path: string, event?: RuntimeEvent, results?: Readonly<Record<string, RuntimeValue>>):
  { ok: true; value: Record<string, JsonValue> } | { ok: false; diagnostic: RuntimeDiagnostic } {
  return ruleDeclaration(ctx, source, rule, event, results, (exec, frame) => Object.fromEntries(Object.entries(bindings)
    .map(([key, value]) => [key, toJson(exec.value(frame, value, `${path}/${key}`))])));
}

/**
 * Task I6: for the rest dialog's downtime moves, the options and bounds of a rule's `choose` step as it would ask them now (with the
 * results of the earlier steps), and, given an `answer`, the checked selection it binds (`selection`). `checkAvailable: false`
 * lists fewer options than the step's minimum instead of failing (the rest reports the unanswerable question).
 */
export function ruleChoice(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, step: Extract<Step, { type: 'choose' }>, path: string,
  event?: RuntimeEvent, results?: Readonly<Record<string, RuntimeValue>>, answer?: unknown, checkAvailable = true):
  { ok: true; value: { options: { id: string; label: string }[]; min: number; max: number; selection?: readonly string[] } }
  | { ok: false; diagnostic: RuntimeDiagnostic } {
  return ruleDeclaration(ctx, source, rule, event, results, (exec, frame) => {
    const choice = exec.choiceOptions(frame, step, path, checkAvailable);
    if (answer === undefined) return choice;
    return { ...choice, selection: Object.freeze(choice.max === 0 ? [] : exec.checkSelection(frame, answer, choice.options.map(option => option.id),
      choice.min, choice.max, path)) };
  });
}

/** Task L2b: the values a collect-only `forEach` produces (see `Execution.collectItems`), for the damage resolution. */
export function ruleCollect(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, step: Extract<Step, { type: 'forEach' }>,
  path: string, event?: RuntimeEvent, results?: Readonly<Record<string, RuntimeValue>>):
  { ok: true; value: readonly RuntimeValue[] } | { ok: false; diagnostic: RuntimeDiagnostic } {
  return ruleDeclaration(ctx, source, rule, event, results, (exec, frame) => exec.collectItems(frame, step, path));
}

export function ruleReport(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, step: Extract<Step, { type: 'report' }>,
  path: string, event?: RuntimeEvent, results?: Readonly<Record<string, RuntimeValue>>):
  { ok: true; value: string } | { ok: false; diagnostic: RuntimeDiagnostic } {
  return ruleDeclaration(ctx, source, rule, event, results, (exec, frame) => exec.reportText(frame, step, path));
}

function ruleDeclaration<T>(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, event: RuntimeEvent | undefined,
  results: Readonly<Record<string, RuntimeValue>> | undefined, read: (exec: Execution, frame: Frame) => T):
  { ok: true; value: T } | { ok: false; diagnostic: RuntimeDiagnostic } {
  try {
    const exec = new Execution({ ...ctx, interactions: undefined }, false);
    const index = source.automation.rules.indexOf(rule);
    const base = index < 0 ? '' : `/rules/${index}`;
    const scope = exec.at(exec.frame(source, rule.trigger), `${base}/trigger`, () => eventValue(rule.trigger, event));
    const frame = exec.frame(source, rule.trigger, scope);
    frame.rule = rule.id;
    for (const [name, value] of Object.entries(results ?? {})) frame.results.set(name, value);
    return { ok: true, value: read(exec, frame) };
  } catch (error) {
    return { ok: false, diagnostic: diagnosticOf(error, source) };
  }
}

/**
 * Task I7 and Z3: fills `{name}` placeholders of an applied effect's text, its name and its own rules' labels and descriptions from
 * its evaluated bindings (validation checks that each placeholder names a scalar binding). The holder keeps the filled texts.
 */
export function fillBoundTexts(definition: Pick<Effect, 'name' | 'text' | 'automation'>, bindings: Readonly<Record<string, unknown>>): void {
  const vars = Object.fromEntries(Object.entries(bindings).map(([key, value]) => [key, String(value)]));
  if (definition.text !== undefined) definition.text = formatText(definition.text, vars);
  definition.name = formatText(definition.name, vars);
  for (const rule of definition.automation?.rules ?? []) {
    if (rule.label !== undefined) rule.label = formatText(rule.label, vars);
    if (rule.description !== undefined) rule.description = formatText(rule.description, vars);
  }
}

/**
 * A roll value of plain dice (the `roll` step's result): the faces of `sides`-sided dice rolled for `sourceName`. Task L2a: the
 * damage resolution binds the dice it counted for a mitigation (`damageDice.as`) the same way.
 */
export function plainRoll(id: string, faces: readonly number[], sides: number, sourceName: string, kind = 'plain', pool = 'dice',
  bonus = 0): RollRef {
  const dice: RollDie[] = faces.map(face => ({ face, sides, kept: true, source: sourceName, pool }));
  const total = dice.reduce((sum, die) => sum + die.face, bonus);
  return new RollRef(id, { kind, tags: kind === 'damage' ? ['damage'] : [], weapon: false, magic: false,
    ...NO_ROLL_IDENTITY, total,
    hasDuality: false, hope: 0, fear: 0, critical: false, outcome: '', successKnown: false, success: false, difficulty: 0, dice });
}

/**
 * Task L1: a declared counter's maximum (raised by `counterMax`, as the `use` step reads it), its spent uses and its reset
 * period, synchronously, from the caller's state.
 */
export function counterUses(ctx: RuntimeContext, source: RuntimeSource, counter: string):
  { ok: true; max: number; used: number; per: Reset } | { ok: false; diagnostic: RuntimeDiagnostic } {
  try {
    const declaration = declarationsOf(source.automation).counters.get(counter);
    if (!declaration) throw new RuntimeFailure('', 'reference', `Undeclared counter "${counter}"`, []);
    const exec = new Execution({ ...ctx, interactions: undefined }, false);
    const max = Math.max(exec.integer(exec.frame(source), declaration.step.max, `${declaration.path}/max`, 0),
      counterOverride(ctx, source, counter));
    return { ok: true, max, used: ctx.state.sources[source.key]?.counters?.[counter]?.used ?? 0, per: declaration.step.per };
  } catch (error) {
    return { ok: false, diagnostic: diagnosticOf(error, source) };
  }
}

/** Action rules whose condition currently holds; condition failures are reported, not hidden. */
export function availableActions(ctx: RuntimeContext, source: RuntimeSource):
  { rules: Rule[]; diagnostics: RuntimeDiagnostic[] } {
  const rules: Rule[] = [];
  const diagnostics: RuntimeDiagnostic[] = [];
  for (const rule of source.automation.rules) {
    if (rule.trigger.type !== 'action') continue;
    const result = ruleCondition(ctx, source, rule);
    if (!result.ok) diagnostics.push(result.diagnostic);
    else if (result.value) rules.push(rule);
  }
  return { rules, diagnostics };
}

/**
 * Collects the passive operations (modifiers, grants and configuration) of active sources. Passive rules
 * never spend, roll or interact, so the staged state is discarded.
 */
export async function collectPassive(ctx: RuntimeContext, sources: readonly RuntimeSource[]):
  Promise<{ operations: Operation[]; diagnostics: RuntimeDiagnostic[] }> {
  const operations: Operation[] = [];
  const diagnostics: RuntimeDiagnostic[] = [];
  for (const source of sources)
    for (const rule of source.automation.rules) {
      if (rule.trigger.type !== 'passive') continue;
      const result = await runRule({ ...ctx, interactions: undefined }, source, rule.id);
      if (result.status === 'completed') operations.push(...result.operations);
      else if (result.status === 'failed') diagnostics.push(...result.diagnostics);
      else if (result.status === 'cancelled')
        diagnostics.push({ path: result.path, code: 'context', source: source.key, message: 'Passive rules cannot ask for input' });
    }
  return { operations, diagnostics };
}

/** Whether passive steps (including branches, loops and called templates) contain a stat step for `stats`. */
function touchesStats(steps: readonly Step[], stats: ReadonlySet<string>, templates: ReadonlyMap<string, Template>,
  seen = new Set<string>()): boolean {
  return Array.isArray(steps) && steps.some(step => {
    if (typeof step !== 'object' || step === null) return false;
    if ((step.type === 'modify' || step.type === 'grant') && stats.has(step.stat)) return true;
    if (step.type === 'generatedWeapon') return touchesStats(step.steps ?? [], stats, templates, seen);
    if (step.type === 'call') {
      const template = templates.get(step.template);
      if (!template || seen.has(template.id)) return !template;
      seen.add(template.id);
      return touchesStats(template.steps, stats, templates, seen);
    }
    return nestedSteps(step).some(nested => touchesStats(nested, stats, templates, seen));
  });
}

/**
 * Synchronously collects the `modify` and source-lifetime `grant` operations for `stats` from the passive rules of
 * active sources, for derived sheet values. Rules without such a step are not evaluated, and other steps of the
 * same rule are skipped unevaluated, so a stat read inside an unrelated rule cannot form a dependency cycle.
 * The caller's state is read directly and never changed; failures are returned as diagnostics.
 */
/** A member of a resource group in the character's resources map: a v2 pool key or a v1-defined resource, each key once. */
export interface GroupMember { group?: string; rank: number; legacy?: LegacyResource; definition?: PoolDefinition }

/**
 * Every key of the character's resources map that an active v2 source defines (as a shared pool) or a v1 source defines
 * (`legacyResources`), each once: a v1 resource stored under a pool's key is that pool, and the v2 definition gives its
 * group. `rank` is v1's resource order: the position where the key was first declared (source position, then
 * declaration index), as v1's `resourceDefinitions` Map keeps it.
 */
export function groupMembers(sources: readonly RuntimeSource[], legacy: readonly LegacyResource[] = []): Map<string, GroupMember> {
  const members = new Map<string, GroupMember>();
  sources.forEach((source, index) => {
    if (source.inactive) return;
    poolDeclarations(source.automation).shared.forEach(({ pool }, j) => {
      const key = `${source.poolScope ?? ''}${pool}`;
      const rank = (source.poolOrder ?? index) * MAX_STATE_ITEMS + j;
      const member = members.get(key);
      if (member) { member.rank = Math.min(member.rank, rank); return; }
      const definition = poolDefinitionByKey(sources, key)!;
      members.set(key, { group: declarationsOf(definition.source.automation).resources.get(definition.resource)!.step.group, rank, definition });
    });
  });
  for (const resource of legacy) {
    const member = members.get(resource.key);
    if (member) { member.rank = Math.min(member.rank, resource.rank); continue; }
    members.set(resource.key, { group: resource.group, rank: resource.rank, legacy: resource });
  }
  return members;
}

/**
 * The value every resource-map key that a v1 or active v2 source defines should hold, where it differs from
 * `ctx.state.pools` (task N2, v1's `syncResources` over v1 and v2 definitions alike): an absent v2 pool becomes its
 * definition's initial value, each value is clamped to 0 and its maximum, then, in v1's resource order (`groupMembers`),
 * to the room its group has left under its own `groupMax`, counting only members that declare a `groupMax`, as v1 does.
 * A value that cannot be evaluated maps to its failure message and leaves the stored value as it is. Used to store and
 * re-clamp values where v1 reads them (`materializeSharedPools`).
 */
export function sharedPoolInitials(ctx: RuntimeContext): Map<string, number | string> {
  const sources = Object.values(ctx.sources ?? {});
  const exec = new Execution({ ...ctx, interactions: undefined }, false);
  const out = new Map<string, number | string>();
  const entries: { key: string; member: GroupMember; value: number; groupMax?: number }[] = [];
  for (const [key, member] of groupMembers(sources, ctx.legacyResources)) {
    try {
      const stored = ctx.state.pools?.[key];
      if (member.definition) {
        const { source, resource } = member.definition;
        const max = exec.resourceMax(source, resource);
        const value = Math.max(0, Math.min(max ?? Infinity, stored ?? exec.initialValue(source, resource)));
        const step = declarationsOf(source.automation).resources.get(resource)!.step;
        entries.push({ key, member, value, ...step.group !== undefined && step.groupMax !== undefined && { groupMax: exec.groupMax(source, resource) } });
      } else {
        const legacy = member.legacy!;
        const value = Math.max(0, Math.min(legacy.max ?? Infinity, stored ?? 0));
        entries.push({ key, member, value, ...legacy.group !== undefined && legacy.groupMax !== undefined && { groupMax: legacy.groupMax } });
      }
    } catch (error) {
      if (!(error instanceof RuntimeFailure) && !(error instanceof EvaluationError)) throw error;
      out.set(key, error.message);
    }
  }
  const used = new Map<string, number>();
  for (const entry of entries.sort((a, b) => a.member.rank - b.member.rank)) {
    if (entry.groupMax !== undefined && entry.member.group !== undefined) {
      const before = used.get(entry.member.group) ?? 0;
      entry.value = Math.max(0, Math.min(entry.value, entry.groupMax - before));
      used.set(entry.member.group, before + entry.value);
    }
    if (ctx.state.pools?.[entry.key] !== entry.value) out.set(entry.key, entry.value);
  }
  return out;
}

/** New values of declared resources after a period reset: shared pools by resources-map key, local resources by source key. */
export interface PeriodResourceResets { pools: Map<string, number>; resources: Map<string, Map<string, number>> }

/**
 * The values v2 `resource` declarations take at a reset event, by v1's rest rules (`applyRest`). With `longRestLoss`, every
 * active source's resource with a `loss` loses it (v1 `longRestLoss`, floored at 0); v1 applies it before the rest ends any
 * effect, so `applyRest` calls this once for the losses (no periods) and again after the effects ended for the resets. Every
 * resource whose `reset.per` is in `periods` is set to its `reset.to`, else its initial value, at least 0 (v1
 * `max(minimumReset ?? 0, resetValue ?? initial)`): a pool unclamped, as v1, a local resource clamped to its maximum. Local
 * resources of every source are reset (v1 also resets the resources of vaulted cards); a shared pool is reset once per key by
 * its defining active source, else by the last inactive source sharing it. A value that cannot be evaluated is left
 * unchanged. Only the context's sources are considered.
 */
export function periodResourceResets(ctx: RuntimeContext, periods: ReadonlySet<Reset>, longRest: boolean): PeriodResourceResets {
  const exec = new Execution({ ...ctx, interactions: undefined }, false);
  const sources = Object.values(ctx.sources ?? {});
  const out: PeriodResourceResets = { pools: new Map(), resources: new Map() };
  const evaluated = (work: () => void) => {
    try { work(); }
    catch (error) { if (!(error instanceof RuntimeFailure) && !(error instanceof EvaluationError)) throw error; }
  };
  const setLocal = (source: RuntimeSource, id: string, value: number) => {
    let map = out.resources.get(source.key);
    if (!map) out.resources.set(source.key, map = new Map());
    map.set(id, value);
  };
  const local = (source: RuntimeSource, id: string) => out.resources.get(source.key)?.get(id) ?? exec.resourceValue(source, id);
  const pool = (key: string, definition: PoolDefinition) => out.pools.get(key)
    ?? ctx.state.pools?.[key] ?? exec.initialValue(definition.source, definition.resource);
  // Each pool key with the source and resource whose declaration rules it.
  const pools = new Map<string, PoolDefinition>();
  sources.forEach(source => {
    for (const { id, pool: shared } of poolDeclarations(source.automation).shared) {
      const key = resolvePool(sources, source, shared).key;
      pools.set(key, poolDefinitionByKey(sources, key) ?? { source, resource: id });
    }
  });
  if (longRest) {
    for (const source of sources) {
      if (source.inactive) continue;
      for (const [id, { step }] of declarationsOf(source.automation).resources)
        if (step.loss !== undefined && step.pool === undefined) evaluated(() => {
          const loss = exec.resourceNumber(source, id, 'loss', step.loss!);
          setLocal(source, id, Math.max(0, local(source, id) - loss));
        });
    }
    for (const [key, definition] of pools) {
      if (definition.source.inactive) continue;
      const step = declarationsOf(definition.source.automation).resources.get(definition.resource)!.step;
      if (step.loss !== undefined) evaluated(() => {
        out.pools.set(key, Math.max(0, pool(key, definition) - exec.resourceNumber(definition.source, definition.resource, 'loss', step.loss!)));
      });
    }
  }
  // v1 writes max(minimumReset ?? 0, resetValue ?? initial) unclamped; its syncResources (and v2's materializeSharedPools for a
  // pool) clamp it to the maximum and group room afterwards. The converter writes minimumReset and resetValue into `reset.to` (task RD3),
  // so the value is `reset.to` or the initial value, at least 0.
  const resetValue = (source: RuntimeSource, id: string, step: Extract<Step, { type: 'resource' }>) => step.reset!.to === undefined
    ? exec.unclampedInitial(source, id) : Math.max(0, exec.resourceNumber(source, id, 'reset/to', step.reset!.to));
  for (const source of sources)
    for (const [id, { step }] of declarationsOf(source.automation).resources)
      if (step.pool === undefined && step.reset && periods.has(step.reset.per))
        evaluated(() => {
          // Nothing re-clamps a local resource after the rest, so it is clamped to its maximum here.
          const max = exec.resourceMax(source, id);
          const value = resetValue(source, id, step);
          setLocal(source, id, max === undefined ? value : Math.min(value, max));
        });
  for (const [key, definition] of pools) {
    const step = declarationsOf(definition.source.automation).resources.get(definition.resource)!.step;
    if (step.reset && periods.has(step.reset.per))
      evaluated(() => out.pools.set(key, resetValue(definition.source, definition.resource, step)));
  }
  return out;
}

/**
 * The highest value a declared resource may hold now: the runtime's own capacity rule (v1 `resourceGroupRoom`, task N2), so
 * the sheet's resource inputs and manual adjustment (F1) use the computation every change step uses. Undefined is uncapped.
 * Throws an `EvaluationError` or runtime failure when a limit cannot be evaluated.
 */
/**
 * Task J0: why a `summonEntities` step of `source` cannot run now (v1's actionBlocker reads it before the uses and the cost): the
 * group of the entity pools is full, or no pool has room. Undefined when it can; a limit that cannot be read gives its message.
 */
export function summonUnavailable(ctx: RuntimeContext, source: RuntimeSource, step: Extract<Step, { type: 'summonEntities' }>): string | undefined {
  try {
    const { pools, room } = new Execution({ ...ctx, interactions: undefined }, false).entityPools(source);
    if (room !== null && room <= 0 || !pools.some(pool => pool.space > 0))
      return formatText(stepText(step, 'unavailable'), { source: source.name });
    return undefined;
  } catch (error) {
    if (error instanceof RuntimeFailure) return error.detail;
    if (error instanceof EvaluationError) return error.message;
    throw error;
  }
}

/** Task J0: the entity pools a summon of `source` would offer now (`SummonRequest.pools`), for display and tests. */
export function summonPools(ctx: RuntimeContext, source: RuntimeSource): Omit<SummonRequest, 'prompt' | 'perAction'> {
  const { pools, ...limits } = new Execution({ ...ctx, interactions: undefined }, false).entityPools(source);
  return { pools: pools.map(({ id, name, label, held, space }) => ({ id, name, label, held, space })), ...limits };
}

export function resourceCapacity(ctx: RuntimeContext, source: RuntimeSource, id: string): number | undefined {
  return new Execution({ ...ctx, interactions: undefined }, false).roomOf(source, id);
}

export function collectPassiveStats(ctx: RuntimeContext, sources: readonly RuntimeSource[], stats: readonly string[]):
  { operations: Operation[]; diagnostics: RuntimeDiagnostic[] } {
  const operations: Operation[] = [];
  const diagnostics: RuntimeDiagnostic[] = [];
  const wanted = new Set(stats);
  const templates = new Map((ctx.templates ?? []).map(template => [template.id, template]));
  const passiveCtx = { ...ctx, interactions: undefined };
  for (const source of sources)
    source.automation.rules.forEach((rule, index) => {
      if (rule.trigger.type !== 'passive' || !touchesStats(rule.steps, wanted, templates)) return;
      const path = `/rules/${index}`;
      try {
        const exec = new Execution(passiveCtx, false);
        const frame = exec.frame(source, rule.trigger);
        frame.rule = rule.id;
        if (rule.condition !== undefined && !exec.boolean(frame, rule.condition, `${path}/condition`)) return;
        exec.passiveStatSteps(frame, rule.steps, `${path}/steps`, wanted);
        operations.push(...exec.operations);
      } catch (error) {
        diagnostics.push(diagnosticOf(error, source));
      }
    });
  return { operations, diagnostics };
}

/** Task TX2b: defined beside the other rule classes in validate.ts (the required texts depend on it). */
export { isPassiveRollModifier };

/**
 * Whether a passive roll modifier applies to a roll. Like a v1 modifier's `roll` target, `action`, `reaction` and
 * `damage` match any tag of the roll, not only its kind: a roll opened with both the reaction and action tags (a
 * reaction button's first bonus) takes `action` modifiers in v1, so it does here. Other targets match as for options.
 */
function passiveRollMatches(trigger: Trigger, roll: RollContextData, meta: RollMeta, holder: string, sourceKey: string): boolean {
  if (trigger.type !== 'roll') return false;
  const byTag = trigger.on === 'action' || trigger.on === 'reaction' || trigger.on === 'damage';
  return rollMatches(byTag ? { ...trigger, on: 'any' } : trigger, roll, meta, holder, sourceKey) && (!byTag || roll.tags.includes(trigger.on));
}

/** One passive roll modifier contribution of a source: its evaluated flat value and dice, and its breakdown label (`texts.applied`). */
export interface PassiveRollModifier { source: string; rule: string; label: string; value: number;
  dice?: { count: number; sides: number; bonus?: number; subtract?: true } }

/**
 * Synchronously collects the `rollModifier` contributions of the passive roll modifier rules of `sources` that
 * apply to a roll, in source and rule order. The caller's state is read directly and never changed. A rule whose
 * condition or values cannot be evaluated is returned as a diagnostic, never skipped.
 */
export function collectPassiveRollModifiers(ctx: RuntimeContext, sources: readonly RuntimeSource[], roll: RollContextData,
  meta: RollMeta): { modifiers: PassiveRollModifier[]; diagnostics: RuntimeDiagnostic[] } {
  const modifiers: PassiveRollModifier[] = [];
  const diagnostics: RuntimeDiagnostic[] = [];
  const passiveCtx = { ...ctx, interactions: undefined };
  for (const source of sources)
    source.automation.rules.forEach((rule, index) => {
      if (!isPassiveRollModifier(rule) || !passiveRollMatches(rule.trigger, roll, meta, ctx.actor, source.key)) return;
      const path = `/rules/${index}`;
      try {
        const exec = new Execution(passiveCtx, false);
        const scope = exec.at(exec.frame(source, rule.trigger), `${path}/trigger`, () => eventValue(rule.trigger, { roll }));
        const frame = exec.frame(source, rule.trigger, scope);
        frame.rule = rule.id;
        if (rule.condition !== undefined && !exec.boolean(frame, rule.condition, `${path}/condition`)) return;
        exec.passiveRollSteps(frame, rule.steps, `${path}/steps`);
        for (const operation of exec.operations)
          if (operation.type === 'rollModifier') {
            if (operation.value !== undefined && typeof operation.value !== 'number') {
              diagnostics.push({ path: `${path}/steps`, code: 'value', source: source.key,
                message: 'A roll modifier value must be a number' });
              continue;
            }
            modifiers.push({ source: source.key, rule: rule.id,
              label: formatText(ruleText(rule, 'applied'), { source: source.name, label: rule.label }), value: operation.value ?? 0,
              ...operation.dice && { dice: operation.dice as unknown as PassiveRollModifier['dice'] } });
          }
      } catch (error) {
        diagnostics.push(diagnosticOf(error, source));
      }
    });
  return { modifiers, diagnostics };
}

/** Watch rules whose condition crossed their edge between two states (`enter`: false→true, `exit`: true→false). */
export function watchTransitions(before: RuntimeContext, after: RuntimeContext, source: RuntimeSource):
  { rules: Rule[]; diagnostics: RuntimeDiagnostic[] } {
  const rules: Rule[] = [];
  const diagnostics: RuntimeDiagnostic[] = [];
  for (const rule of source.automation.rules) {
    if (rule.trigger.type !== 'watch') continue;
    const was = ruleCondition(before, source, rule);
    const now = ruleCondition(after, source, rule);
    if (!was.ok || !now.ok) { diagnostics.push(...[was, now].flatMap(result => result.ok ? [] : [result.diagnostic])); continue; }
    if (rule.trigger.edge === 'enter' ? !was.value && now.value : was.value && !now.value) rules.push(rule);
  }
  return { rules, diagnostics };
}
