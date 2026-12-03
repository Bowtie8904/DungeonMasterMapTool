import type { EntityState } from '../daggerheart/automation-state';
import { ExpressionError, parseExpression, type ExpressionNode } from './expression';
import { TRACKS as TRACK_NAMES, TRAITS, type DefinitionKind, type Trait, type Track, type Value, type ValueType } from './schema';

/** Largest runtime collection, matching the schema's array and persisted-state bounds. */
export const MAX_RUNTIME_ITEMS = 1000;

/** A runtime failure with a stable code; `offset` locates the failing expression node. */
export class EvaluationError extends Error {
  constructor(readonly code: string, readonly detail: string, readonly offset?: number) {
    super(offset === undefined ? detail : `${detail} (column ${offset + 1})`);
    this.name = 'EvaluationError';
  }
}

/**
 * One die of a roll. `option` (task G2e) is the `option:` roll tag of the roll option whose contribution rolled the die (the roll
 * owner writes it into the posted roll's breakdown entry), `""` for every other die. `resource` (task I4b) is the pool whose dice
 * a contribution rolled (`rollModifier.diceResource`, v1's "Dice resource" note on the breakdown entry), `""` otherwise. Expressions
 * also read `index`, the die's position in its roll's `dice` (task I4b, `selectDice`); it is not part of the roll data.
 */
export interface RollDie { face: number; sides: number; kept: boolean; source: string; pool: string; option?: string; resource?: string }
/**
 * The before-roll context exposed as `event.roll`. Identity fields are producer-supplied: `weaponName`/`weaponRange`
 * describe the selected weapon after any profile, `ownWeapon` marks one of the actor's own active weapons,
 * `damageSource` names the source of a damage roll and `spellCard`/`spellDomain` identify the active domain card
 * whose action or spell made the roll. Absent strings are `""` and an absent `ownWeapon` is false.
 */
export interface RollContextData {
  kind: string; tags: string[]; weapon: boolean; magic: boolean; weaponName: string; weaponRange: string;
  ownWeapon: boolean; damageSource: string; spellCard: string; spellDomain: string;
  /** The outcome of the attack roll that this damage roll follows (`hope`, `fear` or `critical`), `""` when unknown or not a damage roll. */
  attackOutcome: string;
}
/** The documented `roll` value. Non-Duality rolls use `hasDuality: false`, zero Hope/Fear and an empty outcome. */
export interface RollData extends RollContextData {
  total: number; hasDuality: boolean; hope: number; fear: number; critical: boolean; outcome: string;
  successKnown: boolean; success: boolean; difficulty: number; dice: RollDie[];
  /** Every face of a posted roll in message order, including faces no expression term accounts for; defaults to the dice faces. */
  faces?: number[];
}
/** A roll context without a weapon, damage source or casting card. */
export const NO_ROLL_IDENTITY = Object.freeze({ weaponName: '', weaponRange: '', ownWeapon: false, damageSource: '',
  spellCard: '', spellDomain: '', attackOutcome: '' });

export class ActorRef { constructor(readonly id: string) { Object.freeze(this); } }
export class EntityRef { constructor(readonly source: string, readonly id: string) { Object.freeze(this); } }
/** `holder` is an actor ID or `entity:<source key>/<entity ID>`. */
export class EffectRef { constructor(readonly holder: string, readonly id: string, readonly key: string) { Object.freeze(this); } }
/** A core track, a source-local resource, or a shared pool by its pool key (task N1, see `resolvePool`). */
export type ResourceTarget = { track: Track } | { source: string; resource: string } | { pool: string };
export class ResourceHandle {
  constructor(readonly actor: string, readonly target: Readonly<ResourceTarget>) { Object.freeze(this); }
  get id(): string { return 'track' in this.target ? this.target.track : 'pool' in this.target ? this.target.pool : this.target.resource; }
}
export class RollRef { constructor(readonly id: string, readonly data: Readonly<RollData>) { Object.freeze(this); } }
export class Optional {
  constructor(readonly present: boolean, readonly value?: RuntimeValue) { Object.freeze(this); }
}
/** An unevaluated, statically validated effect or rule definition passed to a registered handler. */
export class Definition { constructor(readonly kind: DefinitionKind, readonly json: unknown) { Object.freeze(this); } }

export type Handle = ActorRef | EntityRef | EffectRef | ResourceHandle | RollRef;
export type RuntimeValue = number | boolean | string | readonly RuntimeValue[] | RuntimeRecord | Handle | Optional | Definition;
export interface RuntimeRecord { readonly [key: string]: RuntimeValue }

export const ABSENT = new Optional(false);

export interface MarkedTrack { marked: number; max: number }
/** Read model of an actor. `stats` are derived totals; `base` excludes modifiers. */
export interface ActorSnapshot {
  id: string;
  name: string;
  level: number;
  tier: number;
  /** The character has a Spellcast trait (its total may be 0). Absent reads as false. */
  hasSpellcast?: boolean;
  /** HP locked by the character's effects (`lockedHp`); with permanently marked HP it is the floor a clear of HP stops at. */
  lockedHp?: number;
  base: { proficiency: number; spellcast: number; traits: Record<Trait, number> };
  stats: { proficiency: number; spellcast: number; evasion: number; armorScore: number; majorThreshold: number;
    severeThreshold: number; traits: Record<Trait, number> };
  /**
   * `scars` (marked = scars, max = the Hope total before scars) and `permanentHp` (marked = permanently marked HP,
   * max = the HP slots) are the ownerless core pools; a snapshot without them fails any read of them. `gold` (task N2,
   * the character's coins; `current` only, gold has no maximum) is an ownerless core pool too. `companionStress` (task J2:
   * marked = the companion's marked Stress, max = its Stress slots) is present only while the character has a companion.
   */
  tracks: { hp: MarkedTrack; stress: MarkedTrack; armor: MarkedTrack; hope: { current: number; max: number };
    scars?: MarkedTrack; permanentHp?: MarkedTrack; gold?: { current: number }; companionStress?: MarkedTrack };
  /** Active effects by explicit key; `source` is the applying source instance key when known. */
  effects: { id: string; key: string; source?: string; /** DM-managed: never replaced by a stacking rule. */ protected?: boolean;
    /** The effect's named group (task I3, `Effect.group`; v1 `EffectDef.group`). */ group?: string;
    /**
     * The effect's tags (task I7): `effectTags` of the held instance (stored `tags`, or the v1 channel derivation), or the
     * definition's `tags` for an effect applied in the run.
     */ tags?: readonly string[];
    /** Task L3: the instance's saved bindings (`params`, scalars only), which `effectParam` reads. */
    params?: Readonly<Record<string, number | string | boolean>> }[];
  /** Whether the actor belongs to the connected party (for `selectTargets from: "connectedParty"`). */
  connected?: boolean;
  /**
   * Task Z5: the character's spent limited uses as the host lists them in its host-linked copy (`restoreUse`); not readable by
   * expressions.
   */
  spentUses?: readonly import('./schema').SpentUse[];
  /**
   * Task K8: an active actor the sheet knows by identity only (an NPC token, or a character without a saved sheet), offered by
   * `selectTargets from: "anyActor"` alone. Effects can be applied to it; reading its level, stats or tracks, or changing a track,
   * fails (`reference`). Its other fields are placeholders.
   */
  sheetless?: true;
}

/** Task K8: an identity-only actor snapshot (`sheetless`). */
export function sheetlessActor(id: string, name: string): ActorSnapshot {
  const traits = Object.fromEntries(TRAITS.map(trait => [trait, 0])) as Record<Trait, number>;
  const none = { marked: 0, max: 0 };
  return { id, name, level: 0, tier: 0, sheetless: true, base: { proficiency: 0, spellcast: 0, traits },
    stats: { proficiency: 0, spellcast: 0, evasion: 0, armorScore: 0, majorThreshold: 0, severeThreshold: 0, traits },
    tracks: { hp: none, stress: none, armor: none, hope: { current: 0, max: 0 } }, effects: [] };
}

/** Task J4: a domain card of the sheet as `moveCard` reads it. `permanent`: permanently vaulted. */
export interface CardView { name: string; level: number; domain: string; permanent: boolean; own: boolean }
export interface CardZones { loadout: CardView[]; vault: CardView[]; fixed: boolean }

/** Character queries of the acting actor. Domain counts are case-insensitive. */
export interface CharacterQueries {
  hasFeature(name: string): boolean;
  /** A feature of the sheet's own feature list only: no heritage, companion training or effect-granted feature. */
  hasSheetFeature(name: string): boolean;
  /** `includeProtected: false` ignores DM-managed effects (default true). */
  hasEffect(key: string, includeProtected?: boolean): boolean;
  hasCard(id: string): boolean;
  inLoadout(id: string): boolean;
  equipped(kind: 'weapons' | 'armor' | 'items', id?: string): boolean;
  /** Sides of the first damage die of the active weapon in the slot, or 0 when the slot is empty or its damage has no die. */
  weaponDie(slot: 'primary' | 'secondary'): number;
  loadoutCount(domain: string): number;
  cardCount(domain: string): number;
  /**
   * Task G3h: whether an active source defines the character pool `id` (a key of the sheet's resources map): a v1 resource
   * definition (v1 `resourceDefinitions`) or a v2 shared pool. Hope, Stress, HP and armor are tracks, never pools. Optional for
   * callers that build queries by hand; `hasPool` then fails with `reference`.
   */
  hasPool?(id: string): boolean;
  /**
   * Task I7: whether the actor holds an effect carrying the tag (`Effect.tags`; a v1 effect of group `channel` carries
   * `channel` and `channel:<element>`, see `effectTags` in dispatch.ts). Optional like `hasPool`.
   */
  hasEffectTag?(tag: string): boolean;
  /**
   * Task K9: the number state `state` of the first effect of the key (a v1 effect by its name) the actor holds: its saved value, else
   * its declared literal initial value; a v1 effect's `counter.value` for `counter`. Undefined without such an effect or number
   * state. Optional like `hasPool`.
   */
  effectState?(key: string, state: string): number | undefined;
  /**
   * Task J4: the character's domain cards, for `moveCard`: the active loadout and the vault in order, each card's `own` flag marking
   * the loadout card the given source lives on (a card source, or the row a borrowed source was borrowed on). `fixed` is a testing
   * character's fixed loadout. Optional like `hasPool`.
   */
  cards?(source: { key: string; kind: string; name: string }): CardZones;
  /** Task I7: the name of the active weapon in the slot (as `weaponDie` finds it), or undefined when the slot is empty. */
  weaponName?(slot: 'primary' | 'secondary'): string | undefined;
  /** Task I7: the range text of the active weapon in the slot, as saved, or undefined when the slot is empty. */
  weaponRange?(slot: 'primary' | 'secondary'): string | undefined;
  /**
   * Task J2: whether the character's companion can act: an active source declares a companion, the companion exists, it is not
   * unavailable and it has an unmarked Stress slot (v1 `companionAvailable`). Optional like `hasPool`.
   */
  companionAvailable?(): boolean;
  /**
   * Task J2: how many times the companion was trained in the option `id` (its saved training picks of that ID), or 0 while no
   * active source declares a companion (v1 `hasCompanionTraining` is this above 0). Optional like `hasPool`.
   */
  companionTraining?(id: string): number;
  /**
   * Task L3: the saved binding (`params`) `name` of the first held effect with the key, or undefined when none is held or it has no
   * scalar value of that name. Optional like `hasPool`.
   */
  effectParam?(key: string, name: string): number | string | boolean | undefined;
  /** Task I6: the names of the served ancestry catalog's entries, in catalog order. Optional like `hasPool`. */
  ancestries?(): readonly string[];
  /**
   * Task I6: the names of the features of `ancestry` a character may keep, as v1's `ancestryFeatureChoices` lists them (a mixed
   * "A / B": A's first and B's second feature); empty for an ancestry the catalog does not serve. Optional like `hasPool`.
   */
  ancestryFeatures?(ancestry: string): readonly string[];
}

/**
 * Task I7: the tags a held effect carries (`hasEffectTag`). A v2 instance (it has a `key`) carries its stored `tags` only. A v1
 * instance has none except a channel effect: v1 (druid.ts) finds the live channel as the effect of group `channel` and reads its
 * element from the name (`name.replace('Channeling: ', '')`, activateAura), so it carries `channel` and `channel:<element>`, as the
 * converted channel effect does. This is a v1-compatibility path only; SheetQueries.effectTags on the host reads them the same way.
 * The sheet queries, the actor snapshot (dispatch.ts) and the runtime all read tags through this function.
 */
export function effectTags(effect: { name?: unknown; key?: unknown; group?: unknown; tags?: unknown }): string[] {
  if (Array.isArray(effect.tags)) return effect.tags.filter((tag): tag is string => typeof tag === 'string');
  const v1 = typeof effect.key !== 'string' || !effect.key;
  if (v1 && effect.group === 'channel' && typeof effect.name === 'string') return ['channel', `channel:${effect.name.replace('Channeling: ', '')}`];
  return [];
}

export interface EvalEnv {
  /** Top-level scope names (`actor`, `results`, `event`...); undefined means unavailable. */
  root(name: string): RuntimeValue | undefined;
  actor(id: string): ActorSnapshot;
  entity(ref: EntityRef): EntityState;
  queries: CharacterQueries;
  track(name: Track): ResourceHandle;
  resource(id: string): ResourceHandle;
  /**
   * The `option:` roll tag the roll owner writes for the running source's before-roll option with this `presentation.optionId`
   * (task G2e, `optionTag`), or undefined when the source has no tag here.
   */
  optionTag?(optionId: string): string | undefined;
}

export function record(entries: Record<string, RuntimeValue>): RuntimeRecord {
  const out = Object.create(null) as Record<string, RuntimeValue>;
  for (const [key, value] of Object.entries(entries)) out[key] = value;
  return Object.freeze(out);
}

export function isRecord(value: unknown): value is RuntimeRecord {
  return typeof value === 'object' && value !== null && !Array.isArray(value) && Object.getPrototypeOf(value) === null;
}

export function describe(value: RuntimeValue | undefined): string {
  if (value === undefined) return 'nothing';
  if (typeof value === 'number' || typeof value === 'boolean') return `${typeof value} ${String(value)}`;
  if (typeof value === 'string') return `string ${JSON.stringify(value.length > 40 ? `${value.slice(0, 40)}…` : value)}`;
  if (Array.isArray(value)) return `array of ${value.length}`;
  if (value instanceof ActorRef) return 'actor';
  if (value instanceof EntityRef) return 'entity';
  if (value instanceof EffectRef) return 'effect';
  if (value instanceof ResourceHandle) return 'resource';
  if (value instanceof RollRef) return 'roll';
  if (value instanceof Optional) return value.present ? `present optional ${describe(value.value)}` : 'absent optional';
  if (value instanceof Definition) return `${value.kind} definition`;
  return 'object';
}

/** A core pool track the snapshot must carry when an expression reads it; never defaulted. */
export function optionalTrack(actor: ActorSnapshot, track: 'scars' | 'permanentHp' | 'companionStress'): MarkedTrack {
  const value = actor.tracks[track];
  if (!value) throw new EvaluationError('reference', `The ${track} track of actor "${actor.id}" is not available`);
  return value;
}

/** The gold track (coins) the snapshot must carry when an expression reads it; never defaulted. */
export function optionalGold(actor: ActorSnapshot): { current: number } {
  const value = actor.tracks.gold;
  if (!value) throw new EvaluationError('reference', `The gold track of actor "${actor.id}" is not available`);
  return value;
}

const traitRecord = (traits: Record<Trait, number>) => record(Object.fromEntries(TRAITS.map(trait => [trait, traits[trait]])));
const marked = (track: MarkedTrack) => record({ marked: track.marked, max: track.max, available: Math.max(0, track.max - track.marked) });

/** A frozen record whose fields are read from the snapshot on access, so unread derived stats are never computed. */
function lazyFields(fields: Record<string, () => RuntimeValue>): RuntimeRecord {
  const out = Object.create(null) as Record<string, RuntimeValue>;
  for (const [key, get] of Object.entries(fields)) Object.defineProperty(out, key, { enumerable: true, get });
  return Object.freeze(out);
}

export function actorRecord(actor: ActorSnapshot): RuntimeRecord {
  if (actor.sheetless) {
    // Task K8: only the identity of an actor without a character sheet is known.
    const missing = (): never => { throw new EvaluationError('reference', `${actor.name} has no character sheet`); };
    return lazyFields({ id: () => actor.id, name: () => actor.name, level: missing, tier: missing, hasSpellcast: missing, base: missing,
      stats: missing, tracks: missing, effectKeys: () => Object.freeze(actor.effects.map(effect => effect.key)) });
  }
  const stats = actor.stats;
  return record({
    id: actor.id, name: actor.name, level: actor.level, tier: actor.tier, hasSpellcast: actor.hasSpellcast ?? false,
    base: record({ proficiency: actor.base.proficiency, spellcast: actor.base.spellcast, traits: traitRecord(actor.base.traits) }),
    stats: lazyFields({ proficiency: () => stats.proficiency, spellcast: () => stats.spellcast, evasion: () => stats.evasion,
      armorScore: () => stats.armorScore, majorThreshold: () => stats.majorThreshold, severeThreshold: () => stats.severeThreshold,
      traits: () => lazyFields(Object.fromEntries(TRAITS.map(trait => [trait, () => stats.traits[trait]]))) }),
    tracks: lazyFields({ hp: () => marked(actor.tracks.hp), stress: () => marked(actor.tracks.stress), armor: () => marked(actor.tracks.armor),
      hope: () => record({ current: actor.tracks.hope.current, max: actor.tracks.hope.max }),
      scars: () => marked(optionalTrack(actor, 'scars')), permanentHp: () => marked(optionalTrack(actor, 'permanentHp')),
      gold: () => record({ current: optionalGold(actor).current }),
      companionStress: () => marked(optionalTrack(actor, 'companionStress')) }),
    effectKeys: Object.freeze(actor.effects.map(effect => effect.key)),
  });
}

export function rollContextRecord(roll: RollContextData): RuntimeRecord {
  return record({ kind: roll.kind, tags: Object.freeze([...roll.tags]), weapon: roll.weapon, magic: roll.magic,
    weaponName: roll.weaponName, weaponRange: roll.weaponRange, ownWeapon: roll.ownWeapon,
    damageSource: roll.damageSource, spellCard: roll.spellCard, spellDomain: roll.spellDomain, attackOutcome: roll.attackOutcome });
}

/** A die as expressions see it; `index` is its position in its roll's `dice`. */
export function dieRecord(die: RollDie, index: number): RuntimeRecord {
  return record({ face: die.face, sides: die.sides, kept: die.kept, source: die.source, pool: die.pool, option: die.option ?? '',
    resource: die.resource ?? '', index });
}

export function rollRecord(roll: RollData): RuntimeRecord {
  return record({ ...rollContextRecord(roll), total: roll.total, hasDuality: roll.hasDuality, hope: roll.hope, fear: roll.fear,
    critical: roll.critical, outcome: roll.outcome, successKnown: roll.successKnown, success: roll.success,
    difficulty: roll.difficulty, dice: Object.freeze(roll.dice.map(dieRecord)),
    // Every face of the roll in order, kept and dropped, so conditions can test for a face with `contains`. A posted roll lists
    // the message's faces, including faces no expression term accounts for, so `faces` and `dice` need not be index-aligned.
    faces: Object.freeze(roll.faces ? [...roll.faces] : roll.dice.map(die => die.face)) });
}

function fieldsOf(value: RuntimeValue, env: EvalEnv): RuntimeRecord | undefined {
  if (isRecord(value)) return value;
  if (value instanceof ActorRef) return actorRecord(env.actor(value.id));
  if (value instanceof RollRef) return rollRecord(value.data);
  if (value instanceof EntityRef) {
    const entity = env.entity(value);
    return record({ id: entity.id, kind: entity.kind, name: entity.name });
  }
  if (value instanceof EffectRef) return record({ id: value.id, key: value.key });
  if (value instanceof ResourceHandle) return record({ id: value.id });
  return undefined;
}

export function equal(left: RuntimeValue, right: RuntimeValue): boolean {
  if (typeof left === 'number' || typeof left === 'string' || typeof left === 'boolean') {
    if (typeof right !== typeof left) throw new EvaluationError('type', `Cannot compare ${describe(left)} with ${describe(right)}`);
    return left === right;
  }
  if (left instanceof ActorRef) return right instanceof ActorRef ? left.id === right.id : mismatch(left, right);
  if (left instanceof EntityRef)
    return right instanceof EntityRef ? left.source === right.source && left.id === right.id : mismatch(left, right);
  if (left instanceof EffectRef) return right instanceof EffectRef ? left.holder === right.holder && left.id === right.id : mismatch(left, right);
  if (left instanceof RollRef) return right instanceof RollRef ? left.id === right.id : mismatch(left, right);
  if (left instanceof ResourceHandle) {
    if (!(right instanceof ResourceHandle)) return mismatch(left, right);
    const a = left.target, b = right.target;
    return left.actor === right.actor && ('track' in a ? 'track' in b && a.track === b.track
      : 'pool' in a ? 'pool' in b && a.pool === b.pool
      : 'source' in b && a.source === b.source && a.resource === b.resource);
  }
  throw new EvaluationError('type', `Equality requires scalar values or identity handles, not ${describe(left)}`);
}

function mismatch(left: RuntimeValue, right: RuntimeValue): never {
  throw new EvaluationError('type', `Cannot compare ${describe(left)} with ${describe(right)}`);
}

const parsed = new Map<string, ExpressionNode>();

export function parse(text: string): ExpressionNode {
  const cached = parsed.get(text);
  if (cached) return cached;
  let node: ExpressionNode;
  try { node = parseExpression(text); }
  catch (error) {
    if (error instanceof ExpressionError) throw new EvaluationError('expression', error.message);
    throw error;
  }
  if (parsed.size >= 4096) parsed.clear();
  parsed.set(text, node);
  return node;
}

const EQUIPMENT = new Set(['weapons', 'armor', 'items']);
const TRACKS = new Set<string>(TRACK_NAMES);

/** Evaluates a parsed expression. There is no JavaScript evaluation, coercion or implicit default. */
export function evaluate(node: ExpressionNode, env: EvalEnv): RuntimeValue {
  const fail = (code: string, message: string, at: ExpressionNode = node): never => {
    throw new EvaluationError(code, message, at.offset);
  };
  const value = (child: ExpressionNode) => evaluate(child, env);
  const number = (child: ExpressionNode): number => {
    const result = value(child);
    return typeof result === 'number' && Number.isFinite(result) ? result : fail('type', `Expected a finite number, got ${describe(result)}`, child);
  };
  const boolean = (child: ExpressionNode): boolean => {
    const result = value(child);
    return typeof result === 'boolean' ? result : fail('type', `Expected a boolean, got ${describe(result)}`, child);
  };
  const string = (child: ExpressionNode): string => {
    const result = value(child);
    return typeof result === 'string' ? result : fail('type', `Expected a string, got ${describe(result)}`, child);
  };
  const array = (child: ExpressionNode): readonly RuntimeValue[] => {
    const result = value(child);
    if (!Array.isArray(result)) return fail('type', `Expected an array, got ${describe(result)}`, child);
    if (result.length > MAX_RUNTIME_ITEMS) return fail('limit', `Collection has ${result.length} items; at most ${MAX_RUNTIME_ITEMS} are allowed`, child);
    return result as readonly RuntimeValue[];
  };
  const finite = (result: number): number =>
    Number.isFinite(result) ? result : fail('number', 'Calculation produced a nonfinite number');
  const elements = <T>(items: readonly RuntimeValue[], kind: 'number' | 'boolean', at: ExpressionNode): T[] =>
    items.map((item, i) => typeof item === kind && (kind !== 'number' || Number.isFinite(item))
      ? item as T : fail('type', `Element ${i} must be a ${kind}, got ${describe(item)}`, at));
  const optional = (child: ExpressionNode): Optional => {
    const result = value(child);
    return result instanceof Optional ? result : fail('type', `Expected an optional value, got ${describe(result)}`, child);
  };
  const arity = (minimum: number, maximum = minimum) => {
    if (node.kind === 'call' && (node.args.length < minimum || node.args.length > maximum))
      fail('arity', `${node.name} expects ${minimum === maximum ? minimum : `${minimum}-${maximum}`} arguments`);
  };

  switch (node.kind) {
    case 'literal': return node.value;
    case 'reference': {
      let current = env.root(node.path[0]);
      if (current === undefined) return fail('reference', `Unknown or unavailable reference "${node.path.join('.')}"`);
      for (const key of node.path.slice(1)) {
        const fields = fieldsOf(current, env);
        if (!fields || !Object.hasOwn(fields, key))
          return fail('reference', `Unknown or unavailable reference "${node.path.join('.')}"`);
        current = fields[key];
      }
      return current;
    }
    case 'unary':
      if (node.operator === '!') return !boolean(node.operand);
      if (node.operator === '-') return finite(-number(node.operand)) || 0;
      if (node.operator === '+') return number(node.operand);
      return fail('operator', `Unsupported operator "${node.operator}"`);
    case 'binary': {
      const operator = node.operator;
      if (operator === '&&') return boolean(node.left) && boolean(node.right);
      if (operator === '||') return boolean(node.left) || boolean(node.right);
      if (operator === '==' || operator === '!=') {
        const result = equal(value(node.left), value(node.right));
        return operator === '==' ? result : !result;
      }
      const left = number(node.left);
      const right = number(node.right);
      switch (operator) {
        case '+': return finite(left + right);
        case '-': return finite(left - right);
        case '*': return finite(left * right);
        case '/':
        case '%':
          if (right === 0) return fail('number', 'Division by zero', node.right);
          return finite(operator === '/' ? left / right : left % right);
        case '<': return left < right;
        case '<=': return left <= right;
        case '>': return left > right;
        case '>=': return left >= right;
        default: return fail('operator', `Unsupported operator "${operator}"`);
      }
    }
    case 'conditional': return boolean(node.condition) ? value(node.yes) : value(node.no);
    case 'call': {
      const args = node.args;
      switch (node.name) {
        case 'min':
        case 'max': {
          arity(2, 16);
          const numbers = args.map(number);
          return node.name === 'min' ? Math.min(...numbers) : Math.max(...numbers);
        }
        case 'floor': arity(1); return Math.floor(number(args[0]));
        case 'ceil': arity(1); return Math.ceil(number(args[0])) || 0;
        case 'abs': arity(1); return Math.abs(number(args[0]));
        case 'lower': arity(1); return string(args[0]).toLowerCase();
        case 'clamp': {
          arity(3);
          const [subject, low, high] = args.map(number);
          if (low > high) return fail('range', `clamp range is invalid: minimum ${low} exceeds maximum ${high}`);
          return Math.min(high, Math.max(low, subject));
        }
        case 'hasFeature': arity(1); return env.queries.hasFeature(string(args[0]));
        case 'hasSheetFeature': arity(1); return env.queries.hasSheetFeature(string(args[0]));
        case 'hasEffect': arity(1, 2); return env.queries.hasEffect(string(args[0]), args.length > 1 ? boolean(args[1]) : true);
        case 'hasCard': arity(1); return env.queries.hasCard(string(args[0]));
        case 'inLoadout': arity(1); return env.queries.inLoadout(string(args[0]));
        case 'loadoutCount': arity(1); return env.queries.loadoutCount(string(args[0]));
        case 'hasPool': {
          arity(1);
          const id = string(args[0]);
          return env.queries.hasPool ? env.queries.hasPool(id) : fail('reference', 'hasPool is not available here');
        }
        case 'weaponDie': {
          arity(1);
          const slot = string(args[0]);
          return slot === 'primary' || slot === 'secondary' ? env.queries.weaponDie(slot)
            : fail('value', `weaponDie requires "primary" or "secondary", not "${slot}"`, args[0]);
        }
        case 'weaponName':
        case 'weaponRange': {
          arity(1);
          const slot = string(args[0]);
          if (slot !== 'primary' && slot !== 'secondary')
            return fail('value', `${node.name} requires "primary" or "secondary", not "${slot}"`, args[0]);
          const query = node.name === 'weaponName' ? env.queries.weaponName : env.queries.weaponRange;
          if (!query) return fail('reference', `${node.name} is not available here`);
          const found = query.call(env.queries, slot);
          return found === undefined ? ABSENT : new Optional(true, found);
        }
        case 'hasEffectTag': {
          arity(1);
          const tag = string(args[0]);
          return env.queries.hasEffectTag ? env.queries.hasEffectTag(tag) : fail('reference', 'hasEffectTag is not available here');
        }
        case 'effectState': {
          arity(2);
          const key = string(args[0]);
          const state = string(args[1]);
          if (!env.queries.effectState) return fail('reference', 'effectState is not available here');
          const found = env.queries.effectState(key, state);
          return found === undefined ? ABSENT : new Optional(true, found);
        }
        case 'ancestries':
          arity(0);
          return env.queries.ancestries ? Object.freeze([...env.queries.ancestries()]) : fail('reference', 'The ancestry catalog is not available here');
        case 'ancestryFeatures': {
          arity(1);
          const ancestry = string(args[0]);
          return env.queries.ancestryFeatures ? Object.freeze([...env.queries.ancestryFeatures(ancestry)])
            : fail('reference', 'The ancestry catalog is not available here');
        }
        case 'companionAvailable':
          arity(0);
          return env.queries.companionAvailable ? env.queries.companionAvailable() : fail('reference', 'companionAvailable is not available here');
        case 'companionTraining': {
          arity(1);
          const id = string(args[0]);
          return env.queries.companionTraining ? env.queries.companionTraining(id) : fail('reference', 'companionTraining is not available here');
        }
        case 'cardCount': arity(1); return env.queries.cardCount(string(args[0]));
        case 'effectParam': {
          // Task L3: the saved binding `name` of the first held effect with the key, or the default when no held effect of that
          // key has a value of the default's type under that name.
          arity(3);
          const key = string(args[0]);
          const name = string(args[1]);
          const fallback = value(args[2]);
          if (typeof fallback !== 'number' && typeof fallback !== 'string' && typeof fallback !== 'boolean')
            return fail('value', 'effectParam requires a number, string or boolean default', args[2]);
          const held = env.queries.effectParam ? env.queries.effectParam(key, name) : fail('reference', 'effectParam is not available here');
          return typeof held === typeof fallback ? held as number | string | boolean : fallback;
        }
        case 'rollRecord': {
          // Task Z4: the number a requested roll carries under `name` (its `v2record:<name>:<n>` source tag), 0 without one.
          arity(2);
          const roll = value(args[0]);
          if (!(roll instanceof RollRef)) return fail('type', 'rollRecord requires a roll', args[0]);
          const name = string(args[1]);
          const tag = roll.data.tags.find(item => item.startsWith(`v2record:${name}:`));
          const recorded = tag === undefined ? 0 : Number(tag.slice(`v2record:${name}:`.length));
          return Number.isInteger(recorded) && recorded >= 0 ? recorded : fail('value', `The roll's "${name}" record is not a whole number`, args[1]);
        }
        case 'optionTag': {
          arity(1);
          const tag = env.optionTag?.(string(args[0]));
          return tag ?? fail('reference', 'This source has no roll option tag here', args[0]);
        }
        case 'equipped': {
          arity(1, 2);
          const kind = string(args[0]);
          if (!EQUIPMENT.has(kind)) return fail('value', `equipped requires "weapons", "armor" or "items", not "${kind}"`, args[0]);
          return env.queries.equipped(kind as 'weapons' | 'armor' | 'items', args[1] === undefined ? undefined : string(args[1]));
        }
        case 'track': {
          arity(1);
          const key = string(args[0]);
          return TRACKS.has(key) ? env.track(key as Track) : fail('value', `Unknown core track "${key}"`, args[0]);
        }
        case 'resource': arity(1); return env.resource(string(args[0]));
        case 'count': arity(1); return array(args[0]).length;
        case 'contains': {
          arity(2);
          const items = array(args[0]);
          const needle = value(args[1]);
          return items.some(item => equal(item, needle));
        }
        case 'sum': {
          arity(1);
          return finite(elements<number>(array(args[0]), 'number', args[0]).reduce((total, item) => total + item, 0));
        }
        case 'anyOf': arity(1); return elements<boolean>(array(args[0]), 'boolean', args[0]).some(Boolean);
        case 'allOf': arity(1); return elements<boolean>(array(args[0]), 'boolean', args[0]).every(Boolean);
        case 'minOf':
        case 'maxOf': {
          arity(2);
          const items = elements<number>(array(args[0]), 'number', args[0]);
          const fallback = number(args[1]);
          if (!items.length) return fallback;
          return node.name === 'minOf' ? Math.min(...items) : Math.max(...items);
        }
        case 'highest': {
          // Task Z3: the `n` largest numbers, largest first; a stable sort keeps equal numbers in their order.
          arity(2);
          const items = elements<number>(array(args[0]), 'number', args[0]);
          const count = number(args[1]);
          if (!Number.isInteger(count) || count < 0) return fail('range', `Count must be a nonnegative integer, got ${count}`, args[1]);
          return Object.freeze([...items].sort((a, b) => b - a).slice(0, count));
        }
        case 'first': {
          arity(1);
          const items = array(args[0]);
          return items.length ? new Optional(true, items[0]) : ABSENT;
        }
        case 'at': {
          arity(2);
          const items = array(args[0]);
          const index = number(args[1]);
          if (!Number.isInteger(index) || index < 0) return fail('range', `Index must be a nonnegative integer, got ${index}`, args[1]);
          return index < items.length ? new Optional(true, items[index]) : ABSENT;
        }
        case 'present': arity(1); return optional(args[0]).present;
        case 'coalesce': {
          arity(2);
          const item = optional(args[0]);
          return item.present ? item.value! : value(args[1]);
        }
        case 'entityStat': {
          arity(2);
          const entity = value(args[0]);
          if (!(entity instanceof EntityRef)) return fail('type', `Expected an entity, got ${describe(entity)}`, args[0]);
          const key = string(args[1]);
          const stats = env.entity(entity).stats;
          return Object.hasOwn(stats, key) ? stats[key] : fail('reference', `Entity "${entity.id}" has no stat "${key}"`, args[1]);
        }
        default: return fail('function', `Function "${node.name}" is not allowed`);
      }
    }
  }
}

/** Evaluates catalog step data: literals are data, `{expr}` is an expression and other objects are records. */
export function evaluateValue(value: Value, env: EvalEnv, expected?: ValueType): RuntimeValue {
  const target = typeof expected === 'object' && 'optional' in expected ? expected.optional : expected;
  if (typeof target === 'object' && 'definition' in target) return new Definition(target.definition, structuredClone(value));
  if (typeof value === 'number') {
    if (!Number.isFinite(value)) throw new EvaluationError('number', 'Numbers must be finite');
    return value;
  }
  if (typeof value === 'string' || typeof value === 'boolean') return value;
  if (Array.isArray(value)) {
    if (value.length > MAX_RUNTIME_ITEMS) throw new EvaluationError('limit', `Collection has ${value.length} items; at most ${MAX_RUNTIME_ITEMS} are allowed`);
    const element = typeof target === 'object' && 'array' in target ? target.array : undefined;
    return Object.freeze(value.map(item => evaluateValue(item, env, element)));
  }
  if (value === null || typeof value !== 'object') throw new EvaluationError('value', `Malformed value ${JSON.stringify(value)}`);
  if (Object.hasOwn(value, 'expr')) {
    const text = (value as { expr: unknown }).expr;
    if (typeof text !== 'string' || Object.keys(value).length !== 1)
      throw new EvaluationError('expression', 'An expression must be exactly {"expr": "<text>"}');
    return evaluate(parse(text), env);
  }
  const fields = typeof target === 'object' && 'object' in target ? target.object : {};
  return record(Object.fromEntries(Object.entries(value).map(([key, child]) =>
    [key, evaluateValue(child, env, Object.hasOwn(fields, key) ? fields[key] : undefined)])));
}

/** Checks a runtime value against a declared type and returns it with present optionals made explicit. */
export function adapt(value: RuntimeValue, type: ValueType, where: string): RuntimeValue {
  const fail = (expected: string): never => {
    throw new EvaluationError('type', `${where}: expected ${expected}, got ${describe(value)}`);
  };
  if (typeof type === 'string') {
    switch (type) {
      case 'number': return typeof value === 'number' && Number.isFinite(value) ? value : fail('a finite number');
      case 'boolean': return typeof value === 'boolean' ? value : fail('a boolean');
      case 'string': return typeof value === 'string' ? value : fail('a string');
      case 'actor': return value instanceof ActorRef ? value : fail('an actor');
      case 'entity': return value instanceof EntityRef ? value : fail('an entity');
      case 'effect': return value instanceof EffectRef ? value : fail('an effect');
      case 'resource': return value instanceof ResourceHandle ? value : fail('a resource');
      case 'roll': return value instanceof RollRef ? value : fail('a roll');
    }
  }
  if (typeof type !== 'object' || type === null) return fail('a supported type');
  if ('optional' in type) {
    if (value instanceof Optional) return value.present ? new Optional(true, adapt(value.value!, type.optional, where)) : value;
    return new Optional(true, adapt(value, type.optional, where));
  }
  if ('enum' in type) return typeof value === 'string' && type.enum.includes(value) ? value : fail(`one of ${JSON.stringify(type.enum)}`);
  if ('catalog' in type) return typeof value === 'string' ? value : fail(`a ${type.catalog} catalog ID`);
  if ('definition' in type) return value instanceof Definition && value.kind === type.definition ? value : fail(`a ${type.definition} definition`);
  if ('array' in type) {
    if (!Array.isArray(value)) return fail('an array');
    if (value.length > type.maxItems) return fail(`at most ${type.maxItems} items`);
    return Object.freeze((value as readonly RuntimeValue[]).map((item, i) => adapt(item, type.array, `${where}[${i}]`)));
  }
  if ('object' in type) {
    if (!isRecord(value)) return fail('an object');
    const keys = Object.keys(type.object);
    const extra = Object.keys(value).find(key => !Object.hasOwn(type.object, key));
    if (extra !== undefined) return fail(`an object without field "${extra}"`);
    const missing = keys.find(key => !Object.hasOwn(value, key));
    if (missing !== undefined) return fail(`an object with field "${missing}"`);
    return record(Object.fromEntries(keys.map(key => [key, adapt(value[key], type.object[key], `${where}.${key}`)])));
  }
  return fail('a supported type');
}

export type JsonValue = number | boolean | string | null | JsonValue[] | { [key: string]: JsonValue };

/** Serializes runtime values for operations and results. Handles become explicit tagged identities. */
export function toJson(value: RuntimeValue): JsonValue {
  if (typeof value !== 'object') return value;
  if (Array.isArray(value)) return (value as readonly RuntimeValue[]).map(toJson);
  if (value instanceof ActorRef) return { actor: value.id };
  if (value instanceof EntityRef) return { entity: { source: value.source, id: value.id } };
  if (value instanceof EffectRef) return { effect: { holder: value.holder, id: value.id, key: value.key } };
  if (value instanceof ResourceHandle) return { resource: { actor: value.actor, ...value.target } };
  if (value instanceof RollRef) return { roll: structuredClone(value.data) as unknown as JsonValue };
  if (value instanceof Optional) return value.present ? { present: true, value: toJson(value.value!) } : { present: false };
  if (value instanceof Definition) return structuredClone(value.json) as JsonValue;
  return Object.fromEntries(Object.entries(value).map(([key, child]) => [key, toJson(child)]));
}

/**
 * Public expression-evaluation API: evaluates catalog step data (a literal, an `{expr}` or a record of them) in `env` and returns
 * it as JSON, the form operations and results use (handles are tagged identities). Throws `EvaluationError`. To evaluate against
 * a sheet and source, build the environment with `evaluateExpression` in runtime.ts.
 */
export function evaluateToJson(value: Value, env: EvalEnv): JsonValue {
  return toJson(evaluateValue(value, env));
}

/** Rejects a malformed `event.roll` context; omitted identity fields default to `""` or false. */
export function checkRollContext(roll: unknown, where: string): RollContextData {
  const fail = (detail: string): never => { throw new EvaluationError('value', `${where}: ${detail}`); };
  if (typeof roll !== 'object' || roll === null || Array.isArray(roll)) return fail('expected a roll object');
  const data = roll as Record<string, unknown>;
  if (typeof data.kind !== 'string') fail('kind must be a string');
  for (const key of ['weapon', 'magic'] as const) if (typeof data[key] !== 'boolean') fail(`${key} must be a boolean`);
  if (!Array.isArray(data.tags) || data.tags.length > MAX_RUNTIME_ITEMS || data.tags.some(tag => typeof tag !== 'string'))
    fail(`tags must be at most ${MAX_RUNTIME_ITEMS} strings`);
  const identity: Record<string, string | boolean> = { ...NO_ROLL_IDENTITY };
  for (const [key, fallback] of Object.entries(NO_ROLL_IDENTITY)) {
    if (data[key] === undefined) continue;
    if (typeof data[key] !== typeof fallback) fail(`${key} must be a ${typeof fallback}`);
    identity[key] = data[key] as string | boolean;
  }
  const context = { kind: data.kind as string, tags: [...data.tags as string[]], weapon: data.weapon as boolean,
    magic: data.magic as boolean, ...identity } as RollContextData;
  if (!context.weapon && (context.weaponName !== '' || context.weaponRange !== '' || context.ownWeapon))
    fail('a roll without a weapon requires an empty weaponName and weaponRange and ownWeapon false');
  if ((context.spellCard === '') !== (context.spellDomain === ''))
    fail('spellCard and spellDomain must both be set or both be empty');
  if (!['', 'hope', 'fear', 'critical'].includes(context.attackOutcome))
    fail('attackOutcome must be hope, fear, critical or empty');
  if (context.attackOutcome !== '' && context.kind !== 'damage') fail('attackOutcome requires a damage roll');
  return context;
}

/** Rejects malformed roll data supplied by a roll owner or interaction provider. */
export function checkRollData(roll: unknown, where: string): RollData {
  const fail = (detail: string): never => { throw new EvaluationError('value', `${where}: ${detail}`); };
  const context = checkRollContext(roll, where);
  const data = roll as Record<string, unknown>;
  const numbers = ['total', 'hope', 'fear', 'difficulty'] as const;
  const booleans = ['hasDuality', 'critical', 'successKnown', 'success'] as const;
  for (const key of numbers) if (typeof data[key] !== 'number' || !Number.isFinite(data[key])) fail(`${key} must be a finite number`);
  for (const key of booleans) if (typeof data[key] !== 'boolean') fail(`${key} must be a boolean`);
  if (typeof data.outcome !== 'string') fail('outcome must be a string');
  if (!Array.isArray(data.dice) || data.dice.length > MAX_RUNTIME_ITEMS) fail(`dice must be an array of at most ${MAX_RUNTIME_ITEMS} dice`);
  const dice = (data.dice as unknown[]).map((die, i): RollDie => {
    if (typeof die !== 'object' || die === null) return fail(`dice[${i}] must be a die object`);
    const d = die as Record<string, unknown>;
    if (!Number.isInteger(d.sides) || (d.sides as number) < 1) fail(`dice[${i}].sides must be a positive integer`);
    if (typeof d.face !== 'number' || !Number.isFinite(d.face)) fail(`dice[${i}].face must be a finite number`);
    if (typeof d.kept !== 'boolean' || typeof d.source !== 'string' || typeof d.pool !== 'string')
      fail(`dice[${i}] requires boolean kept and string source/pool`);
    if (d.option !== undefined && typeof d.option !== 'string') fail(`dice[${i}].option must be a string`);
    if (d.resource !== undefined && typeof d.resource !== 'string') fail(`dice[${i}].resource must be a string`);
    return { face: d.face as number, sides: d.sides as number, kept: d.kept as boolean, source: d.source as string, pool: d.pool as string,
      ...typeof d.option === 'string' && d.option && { option: d.option },
      ...typeof d.resource === 'string' && d.resource && { resource: d.resource } };
  });
  if (data.faces !== undefined && (!Array.isArray(data.faces) || data.faces.length > MAX_RUNTIME_ITEMS
      || data.faces.some(face => typeof face !== 'number' || !Number.isFinite(face))))
    fail(`faces must be an array of at most ${MAX_RUNTIME_ITEMS} finite numbers`);
  if (!data.hasDuality && (data.hope !== 0 || data.fear !== 0 || data.critical !== false || data.outcome !== ''))
    fail('non-Duality rolls require zero Hope/Fear, critical false and an empty outcome');
  if (!data.successKnown && (data.success !== false || data.difficulty !== 0))
    fail('an unknown success requires success false and difficulty 0');
  return {
    ...context,
    total: data.total as number, hasDuality: data.hasDuality as boolean, hope: data.hope as number, fear: data.fear as number,
    critical: data.critical as boolean, outcome: data.outcome as string, successKnown: data.successKnown as boolean,
    success: data.success as boolean, difficulty: data.difficulty as number, dice,
    ...data.faces !== undefined && { faces: [...data.faces as number[]] },
  };
}
