// The runtime's data model: the sources a workflow runs for, the staged workflow state, interaction requests, the context a
// caller supplies, run results, and the frames and declarations the execution keeps per running rule.

import type { SourceKind, SourceState, StateValue } from '../state';
import { record, type ActorSnapshot, type CharacterQueries, type JsonValue, type RuntimeRecord, type RuntimeValue } from '../evaluate';
import type { Automation, FormStep, Rule, Signature, StateType, Step, Template, Trigger, ValueType } from '../schema';
import type { TransformChoice, TransformRequest } from '../transform';
import { walkSteps } from '../step-tree';

/** Largest die count and die size a runtime roll accepts. */
export const MAX_DICE = 1000;
export const MAX_SIDES = 1000;

/** A source instance whose automation runs. `key` is its `automationState` record key. */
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
   * The Copycat borrowed-card namespace of a borrowed card and its spells (its `Copycat/<card>/` prefix);
   * absent for every other source. Pools the borrowed card or its spells share are kept under that prefix; every other
   * pool is the character's.
   */
  poolScope?: string;
  /**
   * The source is on the sheet but not active (a vault card, carried gear, an item without quantity): its shared
   * resources define no pool; only active sources define pools.
   */
  inactive?: boolean;
  /** An active source's position in the sheet's resource order (see `activeAutomations` in dispatch.ts); absent, list order. */
  poolOrder?: number;
  /** The source's usage key (`feat:<name>`, `card:<name>`...), which a `counterMax` step names. */
  legacyKey?: string;
  /** The name of the feature the source's row shows (armor and weapons), which code-owned report lines use. */
  label?: string;
  /**
   * The character that applied an effect instance (its `sourceActorId`). Its `bindPool {actor: "source"}` bindings
   * resolve to the host-kept mirror of that character's pool (`sourcePoolKey`); without it they bind the holder's own pool.
   */
  applier?: string;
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
   * Shared pool values by pool key (see `resolvePool`): the sheet's character-level `resources` map. Absent keys hold the defining source's initial value. A completed run's staged `pools` must be
   * written back to that map.
   */
  pools?: Record<string, number>;
}

export const CANCELLED: unique symbol = Symbol('automation.cancelled');
export type Answer<T> = T | typeof CANCELLED | Promise<T | typeof CANCELLED>;

export interface ChoiceRequest { prompt: string; options: { id: string; label: string }[]; min: number; max: number; binding?: string }
export interface TargetRequest { prompt: string; candidates: { id: string; name: string }[]; min: number; max: number }
export interface EntityRequest { prompt: string; candidates: { id: string; kind: string; name: string }[]; min: number; max: number }
/**
 * A dice picker: the selectable dice of a roll, each with its position in the roll's `dice` (`index`), its
 * size, face, whether it counts toward the total (`kept`) and the breakdown entry it belongs to (`source`). Answered with indexes.
 */
export interface DiceRequest { prompt: string; dice: { index: number; sides: number; face: number; kept: boolean; source: string }[];
  min: number; max: number }
/**
 * One entity pool a summon may add to: its key (`<source key>/<resource>`), the entity name, the pool's label, the
 * entities it holds and how many more its own maximum leaves room for (its group's limit is the request's `total`/`room`).
 */
export interface SummonPool { id: string; name: string; label: string; held: number; space: number }
/**
 * How many entities to add to each pool (`summonEntities`): at most `perAction` in all and, when the pools share a group
 * limit, `room` more of `total` (`held` are held now). Infinite limits are `null`. Answered with a count per pool ID.
 */
export interface SummonRequest { prompt: string; pools: SummonPool[]; perAction: number; total: number | null; held: number; room: number | null }
/** A domain card of another active character's loadout of printed level 1 to `maxLevel`, to borrow (`borrowCard`). */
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
  /** The singular of `spent`, named when exactly one die was paid for. */
  spentOne?: string;
  /** A damage roll every player can take (`takeDamage`), as direct damage (`direct`). */
  takeDamage?: true; direct?: true;
  /** Shown on the posted roll's card; `{result}` becomes its total. */
  consequence?: string;
  /** The source action ID the roll is also tagged with (`featureAction:<source key>:<action>`). */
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
  /** The ID of the source's action rule whose `requestDamage` is the roll's weapon. */
  weapon?: string;
  /** With `weapon`: the key of the effect the requesting rule applies, whose own rule `weapon` is. */
  weaponEffect?: string;
  /** Numbers the posted roll carries by name (`requestRoll.record`), as `v2record:<name>:<n>` source tags. */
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
  /** The indexes of the dice the player picked. */
  selectDice?(request: DiceRequest): Answer<readonly number[]>;
  requestAmount?(request: AmountRequest): Answer<number>;
  /** How many entities to add to each pool (`summonEntities`), by pool ID; pools left out add none. */
  summonEntities?(request: SummonRequest): Answer<Readonly<Record<string, number>>>;
  /** The card the player borrows (`borrowCard`). */
  borrowCard?(request: BorrowRequest): Answer<BorrowChoice>;
  /** The form a `transform` step applies. */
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

/** Rolls one die per entry of `sides` (`RuntimeContext.rollDice`). */
export type RollDice = (sides: number[]) => number[] | Promise<number[]>;

export interface RuntimeContext {
  /** The acting actor; must be present in `state.actors`. */
  actor: string;
  /** The character whose sheet this is, when the caller knows its ID (display only: a held effect applied by this character binds its own pool). */
  ownActor?: string;
  /**
   * `ancestry` is the sheet's ancestry text (a mixed "A / B"; default: the ancestries joined so) and `ancestryFeature` the
   * one ancestry feature the character keeps (absent while it keeps all of them).
   */
  character: { class: string; subclass: string; ancestries: string[]; community: string; ancestry?: string; ancestryFeature?: string };
  /** Sheet queries of the acting actor; `hasEffect` is answered from the staged actor effects. */
  queries: Omit<CharacterQueries, 'hasEffect'>;
  state: WorkflowState;
  /** Optional pre-payment snapshot for the current before-roll modifier, while spends still use staged state. */
  rollSnapshot?: WorkflowState;
  /** Other sources by key, needed to read resources through explicit cross-source handles. */
  sources?: Readonly<Record<string, RuntimeSource>>;
  templates?: readonly Template[];
  handlers?: Readonly<Record<string, RegisteredHandler>>;
  interactions?: Interactions;
  /**
   * The party: whether each member's player is connected, for `selectTargets from: "connectedParty"`. Only members with a
   * snapshot in `state.actors` are offered; members known by identity alone are hidden.
   */
  party?: readonly PartyMember[];
  /**
   * The name of the acting character's active generated weapon, when a generated weapon is its only active weapon. The
   * `steps` of a `generatedWeapon` step of that name apply only then.
   */
  generatedWeapon?: string;
  rollAvailability?(request: RollRequest): string | undefined;
  /**
   * Why the core death-move dialog cannot be opened for `move` now, read as the
   * availability of a death-move action (`deathMove {move}`) before its uses.
   */
  deathMoveAvailability?(move: string): string | undefined;
  /**
   * The `option:` roll tag the roll owner writes for a before-roll option of `source` (its `presentation.optionId`), which
   * `optionTag("<id>")` reads ; undefined where the owner writes none. Without it, `optionTag` fails the run.
   */
  optionTag?(source: RuntimeSource, optionId: string): string | undefined;
  /**
   * The forms of a family that the served class catalog declares (a `transform` with `catalog`, which
   * reads the Druid class catalog). Without it such a step fails.
   */
  catalogForms?(group: string): readonly FormStep[] | Promise<readonly FormStep[]>;
  /**
   * Rolls one die per entry of `sides` and returns their faces in order (each an integer in 1..its sides). A step asks once
   * for all the dice it needs, so the game can throw them together. Defaults to uniform cryptographic dice.
   */
  rollDice?: RollDice;
  /** Returns a new effect ID (1-300 characters). Defaults to a random UUID. */
  createId?(): string;
}

/** The character's ancestry text (`character.ancestry`). */
export const characterAncestry = (c: RuntimeContext['character']): string => c.ancestry ?? c.ancestries.join(' / ');


export interface RuntimeDiagnostic {
  /** JSON Pointer into the source automation, or into `/templates/<id>` for template steps. */
  path: string;
  code: string;
  message: string;
  source?: string;
  /** Template call chain, outermost first. */
  calls?: string[];
  /** The amount an `unpayable` spend could not pay (structured; `message` is display text only). */
  amount?: number;
}

export type Operation = { type: string } & { [key: string]: JsonValue };

/**
 * A part of a completed run that ran as another source (the `entities.summoned` rules a summon runs for the sources whose
 * entity pools it added to): its source, the operations it covers (`operations`, consecutive, in order) and the staged state after
 * them. A commit splits the run at these parts, so each part is checked as its own source's run (see `commitRun`).
 */
export interface RunSegment { source: string; operations: number; state: WorkflowState }

export type RuntimeResult =
  | { status: 'completed'; state: WorkflowState; operations: Operation[]; reports: string[]; results: Record<string, JsonValue>;
      /** The run's parts by source, in order, when a part ran as another source; absent otherwise. */
      segments?: RunSegment[];
      /** The rule's expression-valued `invite.maxClaims`, evaluated when the run completed. */
      inviteMaxClaims?: number }
  | { status: 'skipped'; reason: string }
  | { status: 'cancelled'; path: string }
  | { status: 'failed'; diagnostics: RuntimeDiagnostic[] };

/** Event data for a run: `{roll}` for roll triggers, the documented event fields for event triggers. */
export type RuntimeEvent = { [key: string]: unknown };

export class RuntimeFailure extends Error {
  constructor(readonly path: string, readonly code: string, readonly detail: string, readonly calls: readonly string[],
    readonly amount?: number) {
    super(`${path}: ${detail}`);
  }
}

export class Cancelled extends Error {
  constructor(readonly path: string) { super(`Cancelled at ${path}`); }
}

export interface Declaration<T extends Step['type']> { step: Extract<Step, { type: T }>; path: string }
export interface Declared {
  resources: Map<string, Declaration<'resource'>>;
  /** Pool bindings by local resource ID. */
  bindings: Map<string, Declaration<'bindPool'>>;
  counters: Map<string, Declaration<'counter'>>;
  states: Map<string, Declaration<'state'>>;
  entities: Set<string>;
  modes: Set<string>;
}

export const declaredCache = new WeakMap<Automation, Declared>();

/** The `form` or `formWaiver` declarations of an automation (top-level steps of its unconditional passive rules). */
export function formSteps<T extends 'form' | 'formWaiver'>(automation: Automation, type: T): Extract<Step, { type: T }>[] {
  return automation.rules.filter(rule => rule.trigger.type === 'passive' && rule.condition === undefined)
    .flatMap(rule => rule.steps.filter((step): step is Extract<Step, { type: T }> => step.type === type));
}

/** Declarations of one automation block: top-level steps of passive rules plus entity kinds and mode groups. */
export function declarationsOf(automation: Automation): Declared {
  const cached = declaredCache.get(automation);
  if (cached) return cached;
  const declared: Declared = { resources: new Map(), bindings: new Map(), counters: new Map(), states: new Map(), entities: new Set(), modes: new Set() };
  automation.rules.forEach((rule, i) => {
    if (rule.trigger.type === 'passive' && rule.condition === undefined)
      rule.steps.forEach((step, j) => {
        const path = `/rules/${i}/steps/${j}`;
        if (step.type === 'resource') declared.resources.set(step.id, { step, path });
        else if (step.type === 'bindPool') declared.bindings.set(step.id, { step, path });
        else if (step.type === 'counter') declared.counters.set(step.id, { step, path });
        else if (step.type === 'state') declared.states.set(step.id, { step, path });
      });
    for (const step of walkSteps(rule.steps)) {
      if (step.type === 'createEntity') declared.entities.add(step.kind);
      if (step.type === 'setMode') declared.modes.add(step.group);
    }
  });
  declaredCache.set(automation, declared);
  return declared;
}

/**
 * The `counterMax` steps of an automation, directly in its unconditional passive rules (a host-read marker, so the
 * host's `SourceAutomation.V2.counterMaximum` reads the same steps).
 */
export function counterMaxima(automation: Automation): Extract<Step, { type: 'counterMax' }>[] {
  // Also read from unvalidated sheet copies, so malformed rules are skipped, not trusted.
  const rules: unknown = automation.rules;
  return (Array.isArray(rules) ? rules as Rule[] : [])
    .filter(rule => rule?.trigger?.type === 'passive' && rule.condition === undefined && Array.isArray(rule.steps))
    .flatMap(rule => rule.steps.filter((step): step is Extract<Step, { type: 'counterMax' }> => step?.type === 'counterMax'
      && typeof step.source === 'string' && typeof step.counter === 'string' && Number.isSafeInteger(step.max)));
}

/**
 * The most uses an active source raises the counter `counter` of `source` to (0 when none does): the `counterMax` steps of the
 * context's active sources that name the source's usage key.
 */
export function counterOverride(ctx: Pick<RuntimeContext, 'sources'>, source: RuntimeSource, counter: string): number {
  if (!source.legacyKey) return 0;
  let max = 0;
  for (const other of Object.values(ctx.sources ?? {})) {
    if (other.inactive) continue;
    for (const step of counterMaxima(other.automation))
      if (step.source === source.legacyKey && step.counter === counter) max = Math.max(max, step.max);
  }
  return max;
}

/** The `entityPool` declarations of an automation, directly in its unconditional passive rules. */
export function entityPoolSteps(automation: Automation): Extract<Step, { type: 'entityPool' }>[] {
  return automation.rules.filter(rule => rule.trigger.type === 'passive' && rule.condition === undefined)
    .flatMap(rule => rule.steps.filter((step): step is Extract<Step, { type: 'entityPool' }> => step.type === 'entityPool'));
}

export interface Frame {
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
   * The bindings (`as`) of `change` steps on another character's track, by the index of the operation each emitted. A
   * report step that states such a binding names it on its operation (`changes`), so the host can restate the line with the amount
   * the live sheet applied.
   */
  changeOps?: Map<string, number>;
}

export function child(frame: Frame, extra?: Record<string, RuntimeValue>): Frame {
  return { ...frame, results: new Map(frame.results), locals: new Map(frame.locals), depth: frame.depth + 1,
    extra: extra ? { ...frame.extra, ...extra } : frame.extra };
}

export function mapRecord(map: ReadonlyMap<string, RuntimeValue>): RuntimeRecord {
  return record(Object.fromEntries(map));
}

/** A record whose fields are computed on access, so reading one resource never evaluates unrelated ones. */
export function lazyRecord(keys: Iterable<string>, get: (key: string) => RuntimeValue): RuntimeRecord {
  const out = Object.create(null) as Record<string, RuntimeValue>;
  for (const key of keys) Object.defineProperty(out, key, { enumerable: true, get: () => get(key) });
  return Object.freeze(out);
}

export function freezeState(value: StateValue): RuntimeValue {
  return Array.isArray(value) ? Object.freeze([...value]) : value as RuntimeValue;
}

export function storable(type: StateType): ValueType {
  return typeof type === 'object' && 'array' in type ? { array: type.array, maxItems: type.maxItems } : type;
}
