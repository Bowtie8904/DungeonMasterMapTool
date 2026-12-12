// One staged run: the `Execution` holds the staged state and operation log, evaluates values in a frame's scope, reads and
// writes source state, and runs step lists through the step handler table (steps/index.ts). Also the runtime mirror of the
// validator's step-context rules.

import type { TextVars } from '../../core/util/text-template';
import { MAX_STATE_ITEMS, MAX_STATE_SOURCES, MAX_STATE_STRING, type EntityState, type SourceState } from '../state';
import { enginePlural } from '../text-source';
import { ABSENT, ActorRef, adapt, effectTags, EntityRef, isRecord, evaluateValue, EvaluationError, record, ResourceHandle, RollRef, Optional, type ActorSnapshot, type EvalEnv, type RuntimeValue } from '../evaluate';
import type { Automation, NumberValue, Step, Template, Track, Trigger, Value, ValueType } from '../schema';
import { isClaimSourceTarget, restRule, MAX_EXPANDED_STEPS, BORROW_CONTEXT, MAX_WORKFLOW_DEPTH, SUMMON_CONTEXT, TRANSFORM_CONTEXT, GAIN_ITEM_CONTEXT } from '../validate';
import { BEFORE_ROLL_DICE, CLAIM_STEPS, PASSIVE_CONTROL_STEPS, PASSIVE_ONLY_STEPS } from '../step-sets';
import { type RuntimeSource, type WorkflowState, CANCELLED, type Answer, type NestedRuns, type Interactions, type RuntimeContext, characterAncestry, type Operation, type RunSegment, RuntimeFailure, Cancelled, declarationsOf, type Frame, mapRecord, lazyRecord, freezeState, storable } from './context';
import { isSourcePoolKey, type PoolDefinition, resolvePool, poolDefinitionByKey, poolUnavailable, groupMembers } from './pools';
import { STEP_HANDLERS, type StepHandler } from './steps';
import { cryptoDice } from './steps/dice';
import { unsupportedStep } from './steps/pipeline';

export const PASSIVE_STEPS: ReadonlySet<string> = new Set([...PASSIVE_ONLY_STEPS, ...PASSIVE_CONTROL_STEPS]);

/** Runtime mirror of the validator's step-context rules, for defense against unvalidated input. */
export function contextProblem(step: Step, trigger: Trigger | undefined, inventory: boolean): string | undefined {
  if (step.type === 'consumeItem' && !inventory) return 'consumeItem requires an inventory or weapon source, not a feature or effect';
  if (!trigger) return undefined;
  // The claimant runs a claim rule of another character's source; it changes only the claimant's tracks and effects.
  if (trigger.type === 'claim') {
    if (!CLAIM_STEPS.has(step.type)) return `${step.type} cannot run in a claim rule`;
    if ((step.type === 'spend' || step.type === 'change') && !(typeof step.resource === 'object' && 'track' in step.resource))
      return 'A claim rule changes only the claimant\'s core tracks';
    // A `change` of a core track may name the inviting character (`event.claim.source`).
    if (step.type === 'change' && step.target !== undefined && !isClaimSourceTarget(step))
      return 'A claim rule changes only the claimant or the inviting character';
    if ((step.type === 'applyEffect' || step.type === 'removeEffect') && step.target !== undefined)
      return 'A claim rule changes only the claimant';
  }
  const passive = trigger.type === 'passive';
  // A rest choice and a downtime action declare how they change the rest with `restConfig`, which a run skips.
  // A death-move action (`move`) is a step of an action rule.
  if (PASSIVE_ONLY_STEPS.has(step.type) && !passive && !(step.type === 'restConfig' && restRule(trigger))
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
  if (step.type === 'gainItem' && trigger.type !== 'action') return GAIN_ITEM_CONTEXT;
  if (step.type === 'transform' && trigger.type !== 'action') return TRANSFORM_CONTEXT;
  if (step.type === 'outgoingDamage' && roll !== 'before') return 'outgoingDamage requires a before-roll trigger';
  if (step.type === 'experienceCost' && roll !== 'before') return 'Experience cost replacement requires a before-roll trigger';
  if (step.type === 'rollOutcome' && roll !== 'after') return 'rollOutcome requires an after-roll trigger';
  if (step.type === 'rollDifficulty' && roll !== 'before') return 'rollDifficulty requires a before-roll trigger';
  if (step.type === 'rollTrait' && roll !== 'before') return 'rollTrait requires a before-roll trigger';
  // `extraDie` runs in both phases: a die of `size` before a roll, the host's extra Hope or Fear die after it.
  if (step.type === 'dualityDice' && (!roll || step.operation !== 'extraDie' && BEFORE_ROLL_DICE.has(step.operation) !== (roll === 'before')))
    return `${step.operation} is not available ${roll ? `${roll} a roll` : 'outside a roll trigger'}`;
  if ((step.type === 'adjustDamage' || step.type === 'damageGate' || step.type === 'damageDice')
      && (trigger.type !== 'event' || trigger.event !== 'damage.before'))
    return `${step.type} requires the damage.before event`;
  return undefined;
}

/**
 * One staged run of rules. Members without `private` are shared with the step handlers (steps/), passive.ts and api.ts, which
 * run as part of the execution; the class is internal to the runtime.
 */
export class Execution {
  readonly staged: WorkflowState;
  /** The state values are read from instead of `staged` while set (a before-roll modifier's pre-payment snapshot). */
  evaluationState?: WorkflowState;
  readonly operations: Operation[] = [];
  readonly reports: string[] = [];
  /** Effects this run applied; a replaceSourceEverywhere replacement removes only effects held before the run. */
  readonly appliedEffects = new Set<string>();
  /** Finished parts of the run that ran as another source (see `RunSegment`), and where the current part starts. */
  readonly segments: RunSegment[] = [];
  segment?: { source: string; start: number };
  /** A roll was requested in this run; a summon cannot then split it into parts (and the other way round). */
  requestedRoll = false;
  private executed = 0;
  private rolls = 0;
  readonly templates = new Map<string, Template>();
  private readonly computing = new Set<string>();
  /** Handles created through read-only pool bindings; writing through one fails. */
  readonly readOnly = new WeakSet<ResourceHandle>();
  /** Effects held by entities during this run, keyed by `entity:<source>/<id>`. */
  readonly entityEffects = new Map<string, { id: string; key: string; source: string }[]>();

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
        // Answered from the staged actor effects too, so an effect applied earlier in the run counts.
        // The snapshot carries `effectTags` of each held instance (the committed sheet's derivation, dispatch.ts); an effect
        // applied in the run carries its definition's tags, which `effectTags` keeps as they are.
        hasEffectTag: tag => actor(this.ctx.actor).effects.some(effect => effectTags({ tags: effect.tags, key: effect.key }).includes(tag)),
        // A held effect's state as the run has staged it; otherwise (an effect without a runtime source) the sheet's query.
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
        // Answered from the staged actor effects too, so an effect applied earlier in the run is read with its bindings.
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
  poolSources(from?: RuntimeSource): RuntimeSource[] {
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
    // A mirror the host has not written (yet) holds nothing.
    if (isSourcePoolKey(key)) return 0;
    if (!definition) throw poolUnavailable(pool);
    return this.initialValue(definition.source, definition.resource);
  }

  /**
   * The value and capacity of the pool stored under `key`; changing a pool requires an active defining source. The
   * capacity is its maximum, lowered by the room its `group` has left.
   */
  poolByKey(key: string, from?: RuntimeSource): { current: number; max?: number } {
    // The holder spends another character's pool through its mirror, which can only fall (its maximum is its value).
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
   * The highest value a resource may hold: its own maximum and, when it declares `group` and
   * `groupMax`, the group maximum minus what the other members hold. A shared pool's group members are the other pools
   * that active sources define with the same group (character-level, in the one resources map); a local resource's are
   * the same source's other local resources of that group. Undefined means uncapped.
   */
  capacity(source: RuntimeSource, id: string, key?: string, from?: RuntimeSource): number | undefined {
    const own = this.resourceMax(source, id);
    const declaration = declarationsOf(source.automation).resources.get(id)!;
    const { group, groupMax } = declaration.step;
    if (group === undefined || groupMax === undefined) return own;
    const cap = this.groupMax(source, id);
    let others = 0;
    if (key !== undefined) {
      // Every other member of the group in the character's one resources map, each key once (a pool shared by several
      // sources is one member), by its stored value (absent is 0).
      const pools = (this.evaluationState ?? this.staged).pools ?? {};
      for (const [other, member] of groupMembers(this.poolSources(from)))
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

  sourceRecord(source: RuntimeSource, frame: Frame, path: string): SourceState {
    let state = this.staged.sources[source.key];
    if (!state) {
      if (Object.keys(this.staged.sources).length >= MAX_STATE_SOURCES)
        this.fail(frame, path, 'limit', `A sheet holds at most ${MAX_STATE_SOURCES} source records`);
      state = { source: { kind: source.kind, name: source.name.slice(0, MAX_STATE_STRING) } };
      this.staged.sources[source.key] = state;
    }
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

  sourceFrame(source: RuntimeSource): Frame {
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

  /** A declared resource's initial value, at least 0, not yet clamped to its maximum. */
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
    // An optional state reads as an optional value: absent while it holds none and declares no initial value.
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

  bind(frame: Frame, step: Step, path: string, output: RuntimeValue | undefined): void {
    const name = 'as' in step ? step.as : undefined;
    if (name === undefined) return;
    if (output === undefined) this.fail(frame, `${path}/as`, 'output', `${step.type} does not return a value`);
    if (frame.results.has(name)) this.fail(frame, `${path}/as`, 'duplicate', `Binding "results.${name}" already exists`);
    frame.results.set(name, output);
    const changes = frame.changeOps ??= new Map();
    if (step.type === 'change' && this.foreignChange === this.operations.length - 1) changes.set(name, this.foreignChange);
    else changes.delete(name);
  }

  /** The index of the last emitted `change` of another character's track (see `Frame.changeOps`). */
  foreignChange = -1;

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

  /** Runs one step through its handler in `STEP_HANDLERS`; a type without one (unvalidated input) is unsupported. */
  private async perform(frame: Frame, step: Step, path: string): Promise<RuntimeValue | undefined> {
    const handler = Object.hasOwn(STEP_HANDLERS, step.type) ? STEP_HANDLERS[step.type] as StepHandler : unsupportedStep;
    return handler(this, frame, step, path);
  }

  // ---- actors ----

  actorSnapshot(frame: Frame, id: string, path: string): ActorSnapshot {
    return Object.hasOwn(this.staged.actors, id) ? this.staged.actors[id]
      : this.fail(frame, path, 'reference', `Actor "${id}" is not available`);
  }

  /** Set while the equipped armor's `armor.cleared` rules run, so their own Armor clears do not run them again. */
  clearingArmor = false;

  // ---- dice ----

  /** Rolls one die per entry of `sides` with the context's roller, in one request (a step's dice are thrown together). */
  async dice(frame: Frame, sides: number[], path: string): Promise<number[]> {
    if (!sides.length) return [];
    const faces = await (this.ctx.rollDice ?? cryptoDice)([...sides]);
    if (!Array.isArray(faces) || faces.length !== sides.length)
      this.fail(frame, path, 'dice', `The die roller returned ${Array.isArray(faces) ? faces.length : 'no'} faces for ${sides.length} dice`);
    faces.forEach((face, i) => {
      if (!Number.isInteger(face) || face < 1 || face > sides[i])
        this.fail(frame, path, 'dice', `The die roller returned ${face} for a d${sides[i]}`);
    });
    return faces;
  }

  nextRoll(): string {
    return `roll-${++this.rolls}`;
  }

  /** The posted roll of an after-roll rule. */
  eventRoll(frame: Frame): RollRef | undefined {
    const event = frame.event;
    return event !== undefined && isRecord(event) && event.roll instanceof RollRef ? event.roll : undefined;
  }

  // ---- interactions ----

  /** A {@link NestedRuns} handle for one roll interaction; it accepts joins only while `during` waits for the answer. */
  nested(): { handle: NestedRuns; during<T>(work: () => Answer<T>): Promise<T | typeof CANCELLED> } {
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

  provider<K extends keyof Interactions>(frame: Frame, name: K, path: string): NonNullable<Interactions[K]> {
    const provider = this.ctx.interactions?.[name];
    return provider ? provider.bind(this.ctx.interactions) as NonNullable<Interactions[K]>
      : this.fail(frame, path, 'interaction', `This workflow needs a "${name}" interaction, but none is available here`);
  }

  async answer<T>(path: string, pending: Answer<T>): Promise<T> {
    const result = await pending;
    if (result === CANCELLED) throw new Cancelled(path);
    return result as T;
  }

  /** Evaluates min/max selection bounds; an expression maximum must stay within its declared maxLimit. */
  bounds(frame: Frame, step: { min: NumberValue; max: NumberValue; maxLimit?: number }, path: string): { min: number; max: number } {
    const min = this.integer(frame, step.min, `${path}/min`, 0);
    const max = this.integer(frame, step.max, `${path}/max`, 0);
    if (typeof step.max !== 'number' && step.maxLimit !== undefined && max > step.maxLimit)
      this.fail(frame, `${path}/max`, 'limit', `The maximum ${max} exceeds the declared maxLimit ${step.maxLimit}`);
    if (min > max) this.fail(frame, `${path}/min`, 'range', `The minimum ${min} exceeds the maximum ${max}`);
    return { min, max };
  }

  /** Checks a selection answer: distinct known IDs, count within bounds. */
  selection(frame: Frame, answer: unknown, known: readonly string[], min: number, max: number, path: string): string[] {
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

  /** `key` is the plural texts.json key of the blocker (`blocked.atLeast.options`, `.targets`, `.entities`). */
  available(frame: Frame, count: number, min: number, key: string, path: string, vars: TextVars = {}): void {
    if (count < min) this.fail(frame, path, 'unavailable', enginePlural(key, min, { ...vars, min, count }));
  }

  /** Checks a selection answer of a `choose` step read through `ruleChoice` (distinct known IDs within its bounds). */
  checkSelection(frame: Frame, answer: unknown, known: readonly string[], min: number, max: number, path: string): string[] {
    return this.selection(frame, answer, known, min, max, path);
  }

  /** Starts a part of the run that runs as `source` (see `RunSegment`); the run's own source ends the part. */
  switchSegment(source: string, main: string): void {
    const current = this.segment ?? { source: main, start: 0 };
    if (current.source === source) return;
    this.segments.push({ source: current.source, operations: this.operations.length - current.start, state: structuredClone(this.staged) });
    this.segment = { source, start: this.operations.length };
  }

  /** The run's parts by source, or undefined when it ran as its own source only. */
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

}
