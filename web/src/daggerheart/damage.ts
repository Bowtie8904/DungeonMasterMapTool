// Incoming damage: thresholds, Armor Slots and config-driven mitigation (automation.mitigation).
// Pure functions over the CharacterSheet so they can be unit-tested without a DOM.

import type { CharacterSheet, InventoryItem } from './data';
import {
  Automation, DiceRoll, EffectDef, ModValue, Resource, activeFeatures, activeWeapons, addEffect, armorOverflowHope, derivedStats, evalValue, loadoutDomainMatches, resourceDefinitions, rollLocal, syncEffectDependencies, syncResources, usesLeft, noUsesLeftText, isTransformationEffect,
} from './engine';
import { formatDamageReport } from './damage-summary';
import { syncDeathState } from './death';
import { armoredTraining, companionAvailable, hasCompanionTraining, markCompanionDamage, resolveBonded } from './companion';
import { vengeanceReport } from './warlock';
import { activeCardSources, activeCards } from './copycat';
import { endEffects } from '../automation-v2/lifecycle';
import {
  applyV2Consequences, applyV2DamageRules, hasV2Consequences, isV2Automation, spendV2Use, staticDamage, v2Blocker, v2Costs, v2Option, v2PoolLabel, v2Scope,
  v2SourceMitigations, v2Uses, type AppliedDamage, type V2Mitigation, type V2Scope,
} from './mitigation-v2';

export type DamageType = 'physical' | 'magic';
/** 0 = none, 1 = Minor, 2 = Major, 3 = Severe, 4 = massive (twice the Severe threshold). */
export type Severity = 0 | 1 | 2 | 3 | 4;
export type SeverityName = 'minor' | 'major' | 'severe' | 'massive';

export const SEVERITY_LABELS = ['None', 'Minor', 'Major', 'Severe', 'Massive'] as const;
const SEVERITY_NAMES: Array<SeverityName | undefined> = [undefined, 'minor', 'major', 'severe', 'massive'];

export type MitigationCost = Partial<Record<Resource, ModValue>>;

export interface MitigationWhen {
  type?: DamageType;
  /** Severity after damage reductions, before severity reductions. */
  severity?: SeverityName[];
  /** Only while an Armor Slot is marked against this damage. */
  armor?: boolean;
  /** Only when marking Armor Slots would mark the last free slot. */
  lastArmor?: boolean;
  /** Only while every Armor Slot is already marked. */
  armorFull?: boolean;
  /** Only when this damage would mark the last Hit Point. */
  lastHp?: boolean;
  /** Only while at most this many Hit Points are unmarked. */
  hpUnmarkedMax?: number;
  /** Only while the value (for example "@cards_splendor") is at least `at`. */
  min?: { value: ModValue; at: number };
  markingHp?: boolean;
  minMarkedHp?: number;
  /** Only when Armor Slots are marked and the damage marks no Hit Points (Glasslight, Flicker of Courage). */
  avoidsAll?: boolean;
}

export interface MitigationRoll {
  /** Number of dice: a value, "hp" (one per HP that would be marked) or "quantity". Default 1. */
  count?: ModValue | 'hp' | 'quantity';
  sides: number;
  /** Without a success face the total reduces the damage; with it, hits scale severity/hp/saveArmor. */
  success?: number;
  /** Every hit applies the effect; otherwise any hit applies it once. */
  each?: boolean;
}

/**
 * Task L2a: a v2 option's `damageDice` as the resolution reads it; `countAt` is the count read with the HP the stage counts (v1
 * `count: "hp"`), and `count` is then unused. It throws when the count cannot be evaluated.
 */
export type CountedRoll = MitigationRoll & { countAt?: (markedHp: number) => number };

export interface MitigationOption {
  texts?: import('./texts').ActionTexts;
  protectionZone?: boolean;
  destroyResourceOnMax?: string;
  reportRoll?: boolean;
  giveFear?: number;
  clearStress?: number;
  hiddenRoll?: boolean;
  gainTokens?: { resource: string; perHp?: number; amount?: number };
  endEffectIfNoHp?: string;
  loadoutDomain?: { domain: string; min: number };
  preserveEffect?: string;
  preserveAfterIncomingDamage?: string;
  patronDice?: 'vengeance';
  companionIntercept?: boolean;
  companionArmored?: boolean;
  markedHpOnly?: boolean;
  reflectHp?: boolean;
  finalSevere?: boolean;
  recoveryChoice?: boolean;
  insteadOfArmor?: boolean;
  id: string;
  label: string;
  description?: string;
  /** Applied automatically whenever its conditions hold. */
  passive?: boolean;
  defaultOn?: boolean;
  requiresEffect?: string;
  endEffect?: string;
  when?: MitigationWhen;
  /** Paid on apply; "@hp" means the HP the damage would mark. */
  cost?: MitigationCost;
  /** Own limit, or "source" to count against the source's `uses`. */
  uses?: Automation['uses'] | 'source';
  consumeItem?: boolean;
  /** The player picks how many times to apply it; cost and dice scale with the quantity. */
  quantity?: boolean;
  halve?: boolean;
  double?: boolean;
  effect?: EffectDef;
  excludesEffect?: string;
  reduce?: ModValue;
  negate?: boolean;
  thresholds?: number;
  severity?: number;
  hp?: number;
  replaceHp?: boolean;
  armorSlots?: number | 'any';
  armorSeverity?: number;
  armorCost?: MitigationCost;
  armorBlocked?: boolean;
  saveArmor?: number;
  roll?: MitigationRoll;
  /** Rolled on apply and posted with the summary, e.g. Shrug It Off's vault check. */
  followUp?: { dice: string; text: string };
  /**
   * Channeling: on apply, stores the damage removed by halving in this effect's `stored` damage option,
   * adding to an existing effect of the same name.
   */
  storeHalvedDamage?: EffectDef;
  /** Capacitor: on apply, stores this option's rolled reduction as the `stored` roll option value of this effect. */
  storeRoll?: EffectDef;
  /** Lightning Scarab: on apply, adds the incoming damage to this custom resource pool. */
  storeDamage?: string;
  /** Hope gained on apply, capped at the Hope slots. */
  gainHope?: number;
  /** Text added to the damage report on apply (consequences for the attacker or nearby creatures). */
  report?: string;
  /** Mandatory Stress marked on apply; Stress that cannot be marked marks HP instead (Bulky). Never blocks damage. */
  markStress?: number;
}

/**
 * Task L2b, set only by an automation v2 rule's declarations (never by v1 data): the option is dropped when the damage marks no
 * HP after replacements (`damageGate marksHp`; v1 drops `clearStress` and Patron Dice options so), the dialog's quantity control
 * (`requestAmount`: its prompt, cost suffix and highest quantity) and the choice it offers (`choose`).
 */
export interface V2OptionHints {
  marksHp?: boolean;
  /**
   * Task L2c: the option keeps its own effect (`damageGate preserveOnHp`/`preserveOnDamage`, v1 `preserveEffect` and
   * `preserveAfterIncomingDamage`): it is dropped with v1's reasons when no HP is marked or no damage is taken, and the effect's
   * end names it in `unlessOption`.
   */
  preserveOnHp?: boolean;
  preserveOnDamage?: boolean;
  quantityLimit?: number;
  quantityPrompt?: string;
  quantityCostSuffix?: string;
  choice?: { prompt: string; ariaLabel?: string; options: { id: string; label: string }[]; defaultId?: string };
}

/** A mitigation option as the damage resolution reads it: v1's fields and the hints of a v2 rule. */
export type ListedOption = MitigationOption & V2OptionHints;

export interface AvailableMitigation {
  /** Unique id within the dialog. */
  id: string;
  key: string;
  source: string;
  automation: Automation;
  option: ListedOption;
  item?: InventoryItem;
  /**
   * Task L1: an option of an automation v2 source (a `damage.before` rule). `option` is then the rule in v1's shape evaluated
   * before the damage is known (labels, activation, costs to show); `computeDamage` evaluates it again against the damage.
   */
  v2?: V2Mitigation;
}

export interface DamageInput {
  /** The recovery the dialog offers (v1 `recoveryChoice`, or the options of a v2 rule's `choose`): "hope" or "stress" for v1. */
  recovery?: string;
  damage: number;
  type: DamageType;
  armor: boolean;
  /** Armor Slots to mark when an option allows any number. */
  armorCount?: number;
  selected: Set<string>;
  quantities?: Record<string, number>;
  /** Dice rolled per option id; extended on demand and kept for the dialog. */
  rolls?: Record<string, number[]>;
}

export interface DamageResult {
  recovery?: string;
  input: number;
  damage: number;
  major: number;
  severe: number;
  incoming: Severity;
  final: Severity;
  negated: boolean;
  hp: number;
  hpBeforeReplace: number;
  armorAllowed: number;
  armorUsed: number;
  armorMarked: number;
  armorBlocked: string | null;
  anyArmor: boolean;
  /** Applied options with their effective multiplier (dice hits / quantity). */
  applied: AvailableMitigation[];
  /** Why a selected or passive option does not apply right now. */
  inactive: Record<string, string>;
  costs: Record<string, number>;
  quantities: Record<string, number>;
  rolls: Record<string, number[]>;
  /** Dice that actually counted for each applied option. */
  used: Record<string, number[]>;
  error: string | null;
}

/** Every mitigation option the character currently has access to. */
export function availableMitigations(c: CharacterSheet): AvailableMitigation[] {
  const out: AvailableMitigation[] = [];
  let scope: V2Scope | undefined;
  const add = (key: string, source: string, a?: Automation, item?: InventoryItem) => {
    // Task L1: an automation v2 source's damage.before rules are its options, in rule order at the source's place.
    if (isV2Automation(a)) {
      scope ??= v2Scope(c);
      for (const v2 of v2SourceMitigations(scope, a, source)) {
        const option = v2Listing(scope, v2, source);
        out.push({ id: `${key}/${option.id}`, key, source, automation: a as unknown as Automation, option, item, v2 });
      }
      return;
    }
    for (const option of [...(a?.mitigation ?? []), ...(a?.conditionalMitigation ?? [])]) {
      if (option.requiresEffect && !c.effects.some((e) => e.name === option.requiresEffect)) continue;
      out.push({ id: `${key}/${option.id}`, key, source, automation: a!, option, item });
    }
  };
  if (c.activeArmor) add(`armor:${c.activeArmor.name}`, c.activeArmor.name, c.activeArmor.automation);
  for (const w of activeWeapons(c)) add(`weapon:${w.name}`, w.name, w.automation);
  for (const f of [...activeFeatures(c), ...c.heritage]) add(`feat:${f.name}`, f.name, f.automation);
  for (const source of activeCardSources(c)) add(source.key, source.name, source.auto);
  for (const i of c.inventory.filter((x) => x.qty > 0)) add(`item:${i.name}`, i.name, i.automation, i);
  for (const e of c.effects) {
    const automation = (e as { automation?: unknown }).automation;
    add(`effect:${e.id}`, e.name, isV2Automation(automation) ? automation as unknown as Automation : { mitigation: e.mitigation });
  }
  return out;
}

/**
 * A v2 option as the dialog lists it before the damage is known: v1's shape with its costs evaluated for no marked HP (v1 shows
 * an `@hp` cost as nothing there). A rule that cannot be read keeps its label and reports the problem as its blocker.
 */
function v2Listing(scope: V2Scope, v2: V2Mitigation, source: string): ListedOption {
  if (v2.problem || !v2.rule) return { id: v2.rule?.id ?? 'unavailable', label: v2.rule?.label ?? source, passive: v2.rule?.trigger.type === 'event' && v2.rule.trigger.activation !== 'optional' || !v2.rule };
  try {
    const { cost, armorCost } = v2Costs(scope, v2, staticDamage());
    return { ...v2Option(scope, v2, staticDamage()), ...Object.keys(cost).length && { cost }, ...Object.keys(armorCost).length && { armorCost } };
  } catch (error) {
    v2.problem = `${v2.rule.label ?? v2.rule.id}: ${(error as Error).message}`;
    return { id: v2.rule.id, label: v2.rule.label ?? v2.rule.id, ...v2.rule.trigger.type === 'event' && v2.rule.trigger.activation !== 'optional' && { passive: true } };
  }
}

export function severityOf(damage: number, major: number, severe: number, massive = true): Severity {
  if (damage <= 0) return 0;
  if (massive && severe > 0 && damage >= severe * 2) return 4;
  if (damage >= severe) return 3;
  if (damage >= major) return 2;
  return 1;
}

function value(v: ModValue | undefined, c: CharacterSheet, hp = 0): number {
  if (typeof v === 'string') {
    const t = v.trim().toLowerCase();
    if (t === '@hp') return hp;
    if (t === '@armorscore') return derivedStats(c).armorSlots;
  }
  return evalValue(v, c);
}

function usageKey(m: AvailableMitigation): { key: string; auto: Automation } | null {
  // A v2 option counts its uses in its source's saved state (`use` steps), not in the sheet's v1 usage.
  if (m.v2) return null;
  const uses = m.option.uses;
  if (!uses) return null;
  if (uses === 'source') return m.automation.uses ? { key: m.key, auto: m.automation } : null;
  return { key: `${m.key}:mitigation:${m.option.id}`, auto: { uses } };
}

/** Conditions that do not depend on the damage being calculated. */
export function mitigationBlocker(c: CharacterSheet, m: AvailableMitigation, type: DamageType, damage = 0, scope?: V2Scope): string | null {
  if (m.v2) return v2Blocker(scope ?? v2Scope(c), m.v2, staticDamage(type, Math.max(0, Math.floor(damage || 0))), m.item);
  const o = m.option;
  if (!loadoutDomainMatches(c, o.loadoutDomain)) return 'Requires more matching domain cards in the active loadout';
  if (o.companionIntercept && !companionAvailable(c)) return 'Your companion is unavailable';
  if (o.companionArmored && !hasCompanionTraining(c, 'armored')) return 'Your companion has not learned Armored';
  if (o.excludesEffect && c.effects.some((e) => e.name === o.excludesEffect)) return 'Effect is already active';
  if (o.requiresEffect && !c.effects.some((e) => e.name === o.requiresEffect)) return 'Required effect is no longer active';
  const u = usageKey(m);
  if (u) {
    const left = usesLeft(c, u.key, u.auto);
    if (left !== null && left <= 0) return noUsesLeftText(u.auto.uses?.per);
  }
  if (o.consumeItem && (!m.item || m.item.qty <= 0)) return 'None left';
  const w = o.when ?? {};
  if (w.type && w.type !== type) return `${w.type === 'magic' ? 'Magic' : 'Physical'} damage only`;
  if (w.hpUnmarkedMax !== undefined && c.hp.slots - c.hp.on > w.hpUnmarkedMax) return `Only with ${w.hpUnmarkedMax} or fewer HP unmarked`;
  if (w.armorFull && c.armorTrack.on < c.armorTrack.slots) return 'Only while every Armor Slot is marked';
  if (w.min && value(w.min.value, c) < w.min.at) return 'Requirement not met';
  for (const res of Object.keys(o.cost ?? {})) {
    if (!['hp', 'stress', 'hope', 'armor'].includes(res) && !resourceDefinitions(c).some((r) => r.id === res)) return `Resource unavailable: ${res}`;
  }
  const gain = o.gainTokens;
  if (gain && !resourceDefinitions(c).some(r => r.id === gain.resource))
    return `Resource unavailable: ${gain.resource}`;
  return null;
}

/** Highest quantity whose scaled cost the character can pay on its own. */
export function quantityMax(c: CharacterSheet, o: ListedOption): number {
  syncResources(c);
  let max = o.quantityLimit ?? 20;
  for (const [res, v] of Object.entries(o.cost ?? {})) {
    const n = value(v, c);
    if (n <= 0) continue;
    const have = res === 'hope' ? c.hope.on
      : res === 'stress' ? c.stress.slots - c.stress.on
        : res === 'hp' ? c.hp.slots - c.hp.on
          : res === 'armor' ? c.armorTrack.slots - c.armorTrack.on
            : c.resources?.[res] ?? 0;
    max = Math.min(max, Math.floor(have / n));
  }
  return Math.max(0, max);
}

function dice(state: Record<string, number[]>, id: string, n: number, sides: number, roll: DiceRoll): number[] {
  const pool = state[id] ??= [];
  while (pool.length < n) pool.push(roll(`1d${sides}`));
  return pool.slice(0, n);
}

export function computeDamage(c: CharacterSheet, options: AvailableMitigation[], input: DamageInput, roll: DiceRoll = rollLocal): DamageResult {
  const d = derivedStats(c);
  const rolls = input.rolls ?? {};
  const used: Record<string, number[]> = {};
  const inactive: Record<string, string> = {};
  const qty = (m: AvailableMitigation) => m.option.quantity ? Math.max(0, Math.floor(input.quantities?.[m.id] ?? 1)) : 1;
  // Task L1: v2 options are read from their damage.before rules against this damage (`event.damage`).
  let scope: V2Scope | undefined;
  const v2 = () => scope ??= v2Scope(c);
  const entered = Math.max(0, Math.floor(input.damage || 0));
  const event = (markedHp = 0) => ({ ...staticDamage(input.type, entered), markedHp });
  let active = options.filter((m) => m.option.passive || input.selected.has(m.id));
  active = active.filter((m) => {
    const why = mitigationBlocker(c, m, input.type, entered, m.v2 ? v2() : undefined) ?? (qty(m) <= 0 ? 'Choose a quantity' : null);
    if (why) inactive[m.id] = why;
    return !why;
  });
  active = active.flatMap(m => {
    if (!m.v2) return [m];
    try {
      return [{ ...m, option: v2Option(v2(), m.v2, event(), qty(m)) }];
    } catch (error) {
      inactive[m.id] = (error as Error).message;
      return [];
    }
  });
  const drop = (pred: (m: AvailableMitigation) => string | null) => {
    active = active.filter((m) => {
      const why = pred(m);
      if (why) inactive[m.id] = why;
      return !why;
    });
  };
  let diceProblem: string | null = null;
  const hits = (m: AvailableMitigation, hpCount = 0): number => {
    const r: CountedRoll | undefined = m.option.roll;
    if (!r) return 1;
    let count: number;
    if (r.countAt) {
      try { count = r.countAt(hpCount); } catch (error) {
        diceProblem ??= `${m.source}: ${(error as Error).message}`;
        count = 0;
      }
    } else count = r.count === 'hp' ? hpCount : r.count === 'quantity' ? qty(m) : r.count === undefined ? 1 : value(r.count, c);
    const faces = dice(rolls, m.id, Math.max(0, count), r.sides, roll);
    used[m.id] = faces;
    if (r.success === undefined) return faces.reduce((a, b) => a + b, 0);
    const n = faces.filter((f) => f >= r.success!).length;
    return r.each ? n : n > 0 ? 1 : 0;
  };
  const effectScale = (m: AvailableMitigation, hpCount = 0) => (m.option.roll?.success !== undefined ? hits(m, hpCount) : 1) * (m.option.roll ? 1 : qty(m));

  const major = d.major + active.reduce((n, m) => n + (m.option.thresholds ?? 0), 0);
  const severe = d.severe + active.reduce((n, m) => n + (m.option.thresholds ?? 0), 0);

  // 1. Resistance (never stacks), then flat and rolled reductions.
  let damage = Math.max(0, Math.floor(input.damage || 0));
  if (active.some((m) => m.option.double && !m.option.when?.severity?.length)) damage *= 2;
  if (active.some((m) => m.option.halve && !m.option.when?.severity?.length)) damage = Math.ceil(damage / 2);
  let reduction = 0;
  for (const m of active.filter((x) => !x.option.when?.severity?.length)) {
    if (m.option.reduce !== undefined) reduction += value(m.option.reduce, c) * qty(m);
    if (m.option.roll && m.option.roll.success === undefined) reduction += hits(m);
  }
  damage = Math.max(0, damage - reduction);

  // 2. Severity from thresholds; severity-conditioned options are checked against it.
  const incoming = severityOf(damage, major, severe);
  drop((m) => {
    const s = m.option.when?.severity;
    if (!s?.length) return null;
    const name = SEVERITY_NAMES[incoming];
    return name && s.includes(name) ? null : `Only on ${s.map((x) => SEVERITY_LABELS[SEVERITY_NAMES.indexOf(x)]).join(' or ')} damage`;
  });
  const negated = incoming > 0 && active.some((m) => m.option.negate);
  drop(m => (m.option.preserveAfterIncomingDamage || m.option.preserveOnDamage) && (incoming === 0 || negated)
    ? 'No damage is being taken; the effect is already maintained' : null);

  // 3. Armor Slots.
  const blockers = active.filter((m) => m.option.armorBlocked);
  const armorBlocked = blockers.length ? `${blockers[0].source}: ${blockers[0].option.label}` : null;
  const free = Math.max(0, c.armorTrack.slots - c.armorTrack.on);
  const base = input.armor && !armorBlocked && !negated && incoming > 0;
  drop(m => m.option.insteadOfArmor && input.armor ? 'Choose Focus or an Armor Slot, not both' : null);
  drop((m) => m.option.when?.armor && !base ? 'Requires marking an Armor Slot' : null);
  const anyArmor = active.some((m) => m.option.armorSlots === 'any');
  const extra = active.reduce((n, m) => n + (typeof m.option.armorSlots === 'number' ? m.option.armorSlots : 0), 0);
  const armorAllowed = armorBlocked ? 0 : anyArmor ? Math.max(1, free) : 1 + extra;
  const armorUsed = !base ? 0 : anyArmor ? Math.max(1, Math.min(armorAllowed, Math.floor(input.armorCount ?? 1))) : 1 + extra;
  drop((m) => m.option.when?.lastArmor && !(armorUsed > 0 && c.armorTrack.on + armorUsed >= c.armorTrack.slots) ? 'Only when marking your last Armor Slot' : null);
  const perSlot = 1 + active.reduce((n, m) => n + (m.option.armorSeverity ?? 0), 0);
  const saved = Math.min(armorUsed, active.reduce((n, m) => n + (m.option.saveArmor ?? 0) * effectScale(m), 0));
  const armorMarked = armorUsed - saved;

  // 4. Severity reductions, then HP.
  let final: Severity = 0;
  let hp = 0;
  if (!negated) {
    const reduce = armorUsed * perSlot + active.reduce((n, m) => n + (m.option.severity ?? 0) * effectScale(m), 0);
    final = Math.max(0, incoming - reduce) as Severity;
    hp = final;
    const before = hp;
    hp = Math.max(0, hp + active.filter((m) => !m.option.when?.lastHp && !m.option.markedHpOnly).reduce((n, m) => n + (m.option.hp ?? 0) * effectScale(m, before), 0));
  }
  const remaining = Math.max(0, c.hp.slots - c.hp.on);
  drop((m) => m.option.when?.lastHp && !(hp > 0 && hp >= remaining) ? 'Only when you would mark your last HP' : null);
  const hpBeforeReplace = Math.min(hp, remaining);
  drop(m => m.option.when?.minMarkedHp && hpBeforeReplace < m.option.when.minMarkedHp
    ? `Requires marking at least ${m.option.when.minMarkedHp} HP` : null);
  hp = Math.max(0, hpBeforeReplace + active.filter(m => m.option.markedHpOnly)
    .reduce((n, m) => n + (m.option.hp ?? 0) * effectScale(m, hpBeforeReplace), 0));
  if (active.some((m) => m.option.replaceHp)) hp = 0;
  hp = Math.min(hp, remaining);
  drop((m) => m.option.when?.markingHp && hpBeforeReplace <= 0 ? 'Requires marking at least one HP' : null);
  drop(m => (m.option.clearStress || m.option.marksHp) && hp <= 0 ? 'Requires marking at least one HP' : null);
  drop(m => (m.option.preserveEffect || m.option.preserveOnHp) && hp <= 0 ? 'No HP will be marked; the effect is already maintained' : null);
  drop(m => m.option.patronDice === 'vengeance' && hp <= 0 ? 'Requires marking at least one HP' : null);
  drop(m => m.option.finalSevere && (negated || final < 3) ? 'Only when taking Severe damage' : null);
  drop(m => m.option.when?.avoidsAll && !(armorUsed > 0 && !negated && hpBeforeReplace === 0 && hp === 0)
    ? 'Only when Armor Slots avoid all damage' : null);

  // 5. Costs.
  const costs: Record<string, number> = {};
  const addCost = (cost: MitigationCost | undefined, times: number) => {
    for (const [res, v] of Object.entries(cost ?? {})) {
      const n = value(v, c, hpBeforeReplace) * times;
      if (n) costs[res] = (costs[res] ?? 0) + n;
    }
  };
  let costProblem: string | null = null;
  const v2CostsOf = (m: AvailableMitigation) => {
    try {
      return v2Costs(v2(), m.v2!, event(hpBeforeReplace));
    } catch (error) {
      costProblem ??= `${m.source}: ${(error as Error).message}`;
      return { cost: {}, armorCost: {} };
    }
  };
  for (const m of active) addCost(m.v2 ? v2CostsOf(m).cost : m.option.cost, qty(m));
  for (const m of active) addCost(m.v2 ? v2CostsOf(m).armorCost : m.option.armorCost, armorMarked);
  for (const m of active.filter(x => (x.option.markStress ?? 0) > 0)) {
    const n = m.option.markStress!;
    const marked = Math.min(n, Math.max(0, c.stress.slots - c.stress.on - (costs.stress ?? 0)));
    if (marked) costs.stress = (costs.stress ?? 0) + marked;
    hp = Math.min(remaining, hp + n - marked);
  }
  const quantities: Record<string, number> = {};
  for (const m of active) if (m.option.quantity) quantities[m.id] = qty(m);
  const result: DamageResult = {
    recovery: input.recovery ?? active.find(m => m.option.choice?.defaultId)?.option.choice?.defaultId ?? (c.hope.on < c.hope.slots ? 'hope' : 'stress'),
    input: Math.max(0, Math.floor(input.damage || 0)), damage: negated ? 0 : damage, major, severe, incoming, final, negated, hp, hpBeforeReplace,
    armorAllowed, armorUsed, armorMarked, armorBlocked, anyArmor, applied: active, inactive, costs, quantities, rolls, used, error: null,
  };
  result.error = diceProblem ?? costProblem ?? consequenceProblem(c, result, input.type) ?? damageBlocker(c, result, input.type, scope);
  return result;
}

/** What a v2 option's consequences see as the resolved damage (`applyV2Consequences`). */
function appliedDamage(r: DamageResult, m: AvailableMitigation, type: DamageType, markedHpWithout?: number): AppliedDamage {
  return { amount: r.input, severity: r.negated ? 0 : r.final, markedHp: r.hp, type, quantity: r.quantities[m.id] ?? 1,
    ...r.recovery !== undefined && { recovery: r.recovery }, ...r.used[m.id] && { faces: r.used[m.id] },
    ...markedHpWithout !== undefined && { markedHpWithout } };
}

/**
 * Task L3: `event.damage.markedHpWithout` of an applied v2 option whose rule reads it: the HP the damage would mark (after
 * replacements) with every other applied option and the same dice but without this one, as v1's `endEffectIfNoHp` resolves it;
 * 0 for a negated damage. Read on the sheet before the damage is applied. Undefined (0 in the scope) for a rule that does not read it.
 */
function hpWithout(c: CharacterSheet, r: DamageResult, m: AvailableMitigation, type: DamageType, roll: DiceRoll): number | undefined {
  if (!m.v2?.rule || !JSON.stringify(m.v2.rule.steps).includes('markedHpWithout')) return undefined;
  if (r.negated) return 0;
  return computeDamage(c, r.applied.filter(other => other !== m), {
    damage: r.input, type, armor: r.armorUsed > 0, armorCount: r.armorUsed,
    selected: new Set(r.applied.map(other => other.id)), quantities: r.quantities, rolls: r.rolls,
  }, roll).hp;
}

/**
 * Task L2a: a consequence of an applied v2 option that cannot be applied (a value that cannot be evaluated), found by applying
 * the consequences to a copy of the sheet, so the dialog shows it before anything is applied.
 */
function consequenceProblem(c: CharacterSheet, r: DamageResult, type: DamageType): string | null {
  const applied = r.applied.filter(m => m.v2 && hasV2Consequences(m.v2));
  if (!applied.length) return null;
  const copy = structuredClone(c);
  try {
    // Only whether every value can be evaluated matters on the copy, so its dice show their lowest faces.
    for (const m of applied) applyV2Consequences(copy, m.v2!, appliedDamage(r, m, type, hpWithout(c, r, m, type, () => 1)), () => 1);
  } catch (error) {
    return (error as Error).message;
  }
  return null;
}

function damageBlocker(c: CharacterSheet, r: DamageResult, type: DamageType, scope?: V2Scope): string | null {
  syncResources(c);
  const v2 = () => scope ??= v2Scope(c);
  for (const m of r.applied.filter(m => m.option.companionIntercept || m.option.gainTokens)) {
    const why = mitigationBlocker(c, m, type);
    if (why) return why;
  }
  const armor = r.armorMarked + (r.costs.armor ?? 0);
  if (armor > c.armorTrack.slots - c.armorTrack.on) return 'Not enough free Armor Slots';
  if ((r.costs.hope ?? 0) > c.hope.on) return 'Not enough Hope';
  if (c.stress.on + (r.costs.stress ?? 0) > c.stress.slots) return 'Not enough free Stress slots';
  if (c.hp.on + r.hp + (r.costs.hp ?? 0) > c.hp.slots && (r.costs.hp ?? 0) > 0) return 'Not enough free HP slots';
  for (const [res, n] of Object.entries(r.costs)) {
    if (['hp', 'stress', 'hope', 'armor'].includes(res)) continue;
    // A v2 option's pool may be shared by a v2 source only (task L1), so its label comes from that declaration.
    const label = resourceDefinitions(c).find((x) => x.id === res)?.label
      ?? (r.applied.some(m => m.v2) ? v2PoolLabel(v2(), res) : undefined);
    if (label === undefined) return `Resource unavailable: ${res}`;
    if ((c.resources?.[res] ?? 0) < n) return `Not enough ${label}`;
  }
  const uses = new Map<string, { left: number; n: number }>();
  for (const m of r.applied) {
    const counters: { key: string; left: () => number }[] = [];
    if (m.v2) {
      try {
        for (const use of v2Uses(v2(), m.v2)) counters.push({ key: use.key, left: () => Math.max(0, use.max - use.used) });
      } catch (error) {
        return `${m.source}: ${(error as Error).message}`;
      }
    } else {
      const u = usageKey(m);
      if (u) counters.push({ key: u.key, left: () => usesLeft(c, u.key, u.auto) ?? Infinity });
    }
    for (const counter of counters) {
      const entry = uses.get(counter.key) ?? { left: counter.left(), n: 0 };
      entry.n++;
      uses.set(counter.key, entry);
      if (entry.n > entry.left) return `${m.source}: not enough uses left`;
    }
  }
  return null;
}

/** Marks HP and Armor Slots, pays costs, counts uses, consumes items. Returns the chat summary, or null when blocked. */
export function applyDamage(c: CharacterSheet, r: DamageResult, type: DamageType, roll: DiceRoll = rollLocal): string | null {
  if (damageBlocker(c, r, type)) return null;
  const expiringZeroHpEffects = r.hp === 0 && !r.negated ? r.applied.filter(m => m.option.endEffectIfNoHp
    && computeDamage(c, r.applied.filter(other => other !== m), {
      damage: r.input, type, armor: r.armorUsed > 0, armorCount: r.armorUsed,
      selected: new Set(r.applied.map(other => other.id)), quantities: r.quantities, rolls: r.rolls,
    }, roll).hp > 0).map(m => m.option.endEffectIfNoHp) : [];
  // Task L3: the v2 counterpart, read on the sheet before the damage changes it.
  const without = new Map(r.applied.flatMap(m => m.v2 ? [[m, hpWithout(c, r, m, type, roll)] as const] : []));
  const armor = r.armorMarked + (r.costs.armor ?? 0);
  const hpMarked = Math.min(r.hp, Math.max(0, c.hp.slots - c.hp.on));
  c.armorTrack.on = Math.min(c.armorTrack.slots, c.armorTrack.on + armor);
  c.hp.on = Math.min(c.hp.slots, c.hp.on + r.hp + (r.costs.hp ?? 0));
  c.stress.on = Math.min(c.stress.slots, c.stress.on + (r.costs.stress ?? 0));
  c.hope.on = Math.max(0, c.hope.on - (r.costs.hope ?? 0));
  if (r.hp > 0) for (const effect of c.effects) {
    if (effect.endOnMarkedHp && r.applied.some(m => m.option.preserveEffect === effect.name)
        // Task L2c: a v2 effect kept by its own option gets the same receipt, which the host's hp.marked of the saved change
        // reads (HostEffectLifecycle), as v1's WitchEffects.normalize reads v1's.
        || r.applied.some(m => m.option.preserveOnHp && m.v2?.source?.key === `effect:${effect.id}`))
      effect.hpMaintenance = (effect.hpMaintenance ?? 0) + 1;
  }
  c.effects = c.effects.filter(e => !(e.stance && ((!r.negated && r.final >= 3) || c.hp.on >= c.hp.slots))
    && !(e.endOnMarkedHpCount && hpMarked >= e.endOnMarkedHpCount)
    && !(e.endOnMarkedHp && r.hp > 0 && !r.applied.some(m => m.option.preserveEffect === e.name))
    && !(e.endOnDamage && !r.negated && r.final >= e.endOnDamage)
    && !(e.endAfterIncomingDamage && !r.negated && r.incoming > 0
      && !r.applied.some(m => m.option.preserveAfterIncomingDamage === e.name))
    && !(isTransformationEffect(e) && c.hp.on >= c.hp.slots)
    && !(!r.negated && r.final >= 3 && e.endOnSourceSevere && !e.sourceActorId));
  // Task G3a: the v2 effect lifecycle's damage.after and hp.marked events (a negated hit reports amount 0 and severity 0).
  // Task L2c: the applied options of v2 effects that keep their effect (`presentation.optionId`) are the events' option tags, as
  // a roll's selected options are for its events, so an end naming one in `unlessOption` keeps the effect.
  const rollTags = r.applied.flatMap(m => m.v2?.source?.kind === 'effect' && m.v2.rule?.presentation?.optionId !== undefined
    ? [`option:${m.v2.source.key}:${m.v2.rule.presentation.optionId}`] : []);
  const lifecycle = [
    endEffects(c, { event: 'damage.after', data: { damage: { amount: r.negated ? 0 : r.damage, severity: r.negated ? 0 : r.final,
      markedHp: hpMarked, type, armorMarked: armor } }, rollTags }),
    // v1's count: the HP the damage itself marked, not HP an option's cost marked.
    ...hpMarked > 0 ? [endEffects(c, { event: 'hp.marked', data: { marked: { count: hpMarked, damage: true, stress: r.costs.stress ?? 0 } }, rollTags })] : [],
  ];
  syncEffectDependencies(c);
  for (const [res, n] of Object.entries(r.costs)) {
    if (!['hp', 'stress', 'hope', 'armor'].includes(res)) c.resources![res] = Math.max(0, (c.resources![res] ?? 0) - n);
  }
  const notes: string[] = [];
  // Task L2c: a v2 card's damage.after rules (v1 `conditionalDamageRewards`) apply here, in card order, as v1's rewards.
  const afterDamage = { amount: r.negated ? 0 : r.damage, severity: r.negated ? 0 : r.final, markedHp: hpMarked, type, armorMarked: armor };
  for (const card of activeCards(c)) {
    if (isV2Automation(card.automation)) {
      notes.push(...applyV2DamageRules(c, card.automation, card.name, afterDamage, roll));
      continue;
    }
    for (const reward of card.automation?.conditionalDamageRewards ?? []) {
      if (!loadoutDomainMatches(c, reward.loadoutDomain) || r.hp < reward.minHp || hpMarked < 1
          || reward.noArmorMarked && armor > 0) continue;
      if (reward.gainHope) {
        const gained = Math.min(reward.gainHope, Math.max(0, c.hope.slots - c.hope.on));
        c.hope.on += gained;
        notes.push(`${card.name}: gained ${gained} Hope.`);
      }
      if (reward.clearArmor) {
        const cleared = Math.min(reward.clearArmor, c.armorTrack.on);
        c.armorTrack.on -= cleared;
        notes.push(`${card.name}: cleared ${cleared} Armor Slot${cleared === 1 ? '' : 's'}.`);
        const overflow = armorOverflowHope(c, reward.clearArmor, cleared);
        if (overflow) notes.push(overflow);
      }
    }
  }
  for (const m of r.applied) {
    if (m.option.destroyResourceOnMax && r.used[m.id]?.includes(m.option.roll!.sides)) {
      c.resources ??= {};
      c.resources[m.option.destroyResourceOnMax] = 0;
      notes.push(`${m.option.label}: maximum Ward Die result; the trinket is destroyed after reducing this damage.`);
    }
    if (m.option.gainTokens && hpMarked > 0) {
      const gain = m.option.gainTokens;
      const definition = resourceDefinitions(c).find(resource => resource.id === gain.resource);
      if (!definition) throw new Error(`Resource unavailable: ${gain.resource}`);
      const before = c.resources?.[gain.resource] ?? 0;
      const amount = Math.max(0, gain.amount ?? hpMarked * (gain.perHp ?? 1));
      const max = definition.max === undefined ? Infinity : Math.max(0, evalValue(definition.max, c));
      c.resources ??= {};
      c.resources[gain.resource] = Math.min(max, before + amount);
      notes.push(`${m.source}: gained ${c.resources[gain.resource] - before} ${definition.label}.`);
    }
    if (m.option.clearStress && hpMarked > 0) {
      const cleared = Math.min(m.option.clearStress, c.stress.on);
      c.stress.on -= cleared;
      notes.push(`${m.source}: cleared ${cleared} Stress.`);
    }
    if (m.option.patronDice === 'vengeance') notes.push(vengeanceReport(c, r.hp, roll));
    // Task J2: a v2 option names the trained Armored option and its own source instead of v1's fixed names.
    if (m.option.companionIntercept) notes.push(m.option.companionArmored
      ? m.v2 ? `${armoredTraining(c) ?? 'Armored'}: marked one owner Armor Slot instead of companion Stress for ${m.source}.`
        : 'Armored: marked one owner Armor Slot instead of companion Stress for Loyal Friend.'
      : markCompanionDamage(c));
    if (m.option.reflectHp) notes.push(`Eye for an Eye: the adversary within Melee range marks ${r.hp} HP.`);
    // A v2 rule's `choose` is applied by its consequence steps below.
    if (m.option.recoveryChoice && !m.v2) {
      if (r.recovery === 'stress') {
        const n = Math.min(1, c.stress.on);
        c.stress.on -= n;
        notes.push(`Not Done Yet: cleared ${n} Stress.`);
      } else {
        const n = Math.min(1, c.hope.slots - c.hope.on);
        c.hope.on += n;
        notes.push(`Not Done Yet: gained ${n} Hope.`);
      }
    }
    if (m.option.effect) addEffect(c, m.option.effect, m.source);
    // Task L2a: a v2 option's consequence steps, where v1 applied its effect, stored rolls and damage, ended effects and follow-up.
    if (m.v2 && hasV2Consequences(m.v2)) notes.push(...applyV2Consequences(c, m.v2, appliedDamage(r, m, type, without.get(m)), roll));
    if (m.option.storeHalvedDamage && m.option.halve) {
      const stored = Math.max(0, Math.floor(r.input) - Math.ceil(Math.floor(r.input) / 2));
      const definition = m.option.storeHalvedDamage;
      const previous = c.effects.find(e => e.name === definition.name);
      const total = stored + Number(previous?.rollOptions?.find(o => o.id === 'stored')?.value ?? 0);
      if (total > 0) {
        addEffect(c, {
          ...structuredClone(definition),
          text: `${definition.text ?? ''} Stored: ${total} damage.`.trim(),
          rollOptions: (definition.rollOptions ?? []).map(o => o.id === 'stored' ? { ...o, value: total } : o),
        }, m.source);
        notes.push(`${definition.name}: stored ${stored} damage (${total} total) for the next damage roll with ${m.source}.`);
      }
    }
    if (m.option.storeRoll && r.used[m.id]?.length) {
      const stored = r.used[m.id].reduce((a, b) => a + b, 0);
      const definition = m.option.storeRoll;
      addEffect(c, {
        ...structuredClone(definition),
        text: `${definition.text ?? ''} Stored: +${stored}.`.trim(),
        rollOptions: (definition.rollOptions ?? []).map(o => o.id === 'stored' ? { ...o, value: stored } : o),
      }, m.source);
      notes.push(`${definition.name}: stored +${stored} for your next magic damage roll.`);
    }
    if (m.option.gainHope) {
      const gained = Math.min(m.option.gainHope, Math.max(0, c.hope.slots - c.hope.on));
      c.hope.on += gained;
      notes.push(`${m.option.label}: gained ${gained} Hope.`);
    }
    if (m.option.storeDamage) {
      const pool = m.option.storeDamage;
      const stored = Math.max(0, Math.floor(r.input));
      c.resources = { ...c.resources, [pool]: (c.resources?.[pool] ?? 0) + stored };
      notes.push(`${m.option.label}: stored ${stored} damage (${c.resources[pool]} total).`);
    }
    if (m.option.report) notes.push(`${m.option.label}: ${m.option.report}`);
    if (m.option.endEffect) c.effects = c.effects.filter(e => e.name !== m.option.endEffect);
    if (m.option.endEffectIfNoHp && expiringZeroHpEffects.includes(m.option.endEffectIfNoHp))
      c.effects = c.effects.filter(e => e.name !== m.option.endEffectIfNoHp);
    const u = usageKey(m);
    if (u) {
      const entry = c.usage[u.key] ?? { used: 0, per: u.auto.uses!.per };
      entry.used++;
      c.usage[u.key] = entry;
    }
    // Task L1: a v2 option spends one use of each counter its rule uses, in its source's saved state.
    if (m.v2?.source) for (const use of v2Uses(v2Scope(c), m.v2)) spendV2Use(c, m.v2.source, use.counter, use.used, use.per);
    if (m.option.consumeItem && m.item && m.item.qty > 0) m.item.qty--;
    if (m.option.followUp) notes.push(`${m.option.label}: rolled ${roll(m.option.followUp.dice)} (${m.option.followUp.text})`);
  }
  for (const problem of lifecycle.flatMap(result => result.problems))
    notes.push(`${problem.name}: its end condition could not be checked (${problem.message}); the effect was kept.`);
  // Task G3h: the report lines of the consequences (effect.expired rules) of the effects the damage ended.
  notes.push(...lifecycle.flatMap(result => result.reports));
  syncEffectDependencies(c);
  const bonded = resolveBonded(c, roll);
  if (bonded) notes.push(bonded);
  syncDeathState(c);
  return damageSummary(c, r, type, notes);
}

const COST_LABELS: Record<string, string> = { hope: 'Hope', stress: 'Stress', armor: 'Armor Slot', hp: 'HP', gold: 'gold coins' };

/**
 * v1 `costText` for mitigation costs, which also names a character pool that only a v2 source shares by its declared label
 * (task L1; v1's `costText` knows v1 resource definitions only and would show the pool's ID).
 */
export function mitigationCostText(cost: MitigationCost | Record<string, number> | undefined, c: CharacterSheet): string {
  let scope: V2Scope | undefined;
  const parts: string[] = [];
  for (const [res, value] of Object.entries(cost ?? {})) {
    if (value === undefined) continue;
    const n = evalValue(value, c);
    if (n) parts.push(`${n} ${COST_LABELS[res] ?? resourceDefinitions(c).find(r => r.id === res)?.label ?? v2PoolLabel(scope ??= v2Scope(c), res) ?? res}`);
  }
  return parts.join(', ');
}

export function damageSummary(c: CharacterSheet, r: DamageResult, type: DamageType, notes: string[] = []): string {
  const used = r.applied.map((m) => {
    const faces = r.used[m.id];
    return `${m.option.label}${m.option.quantity ? ` x${r.quantities[m.id]}` : ''}${faces?.length ? ` [${faces.join(', ')}]` : ''}`;
  });
  if (r.armorUsed) used.unshift(`${r.armorUsed} Armor Slot${r.armorUsed === 1 ? '' : 's'}${r.armorMarked !== r.armorUsed ? ` (${r.armorMarked} marked)` : ''}`);
  const severity = r.negated ? 'Negated' : `${SEVERITY_LABELS[r.incoming]}${r.final !== r.incoming ? ` → ${SEVERITY_LABELS[r.final]}` : ''}`;
  const cost = mitigationCostText(r.costs, c);
  return formatDamageReport({
    name: c.name || 'Character', input: r.input, damage: r.damage, type, severity, hp: r.hp,
    lines: [...used.map((u) => `Used ${u}`), ...(cost ? [`Paid ${cost}`] : []), ...notes],
  });
}
