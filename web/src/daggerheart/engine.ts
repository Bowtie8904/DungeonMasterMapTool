// Automation engine for the dmmap-daggerheart data format (see docs/DAGGERHEART_DATA.md).
// Pure functions over the CharacterSheet so they can be unit-tested without a DOM.

import { formatText, type TextVars } from '../core/util/text-template';
import { signed } from '../core/util/format';
import { currentSession } from '../core/session';
import { CharacterSheet, Feature, Weapon, TraitName, TRAIT_ORDER, tierOf } from './data';
import { featureOrigin } from './feature-origin';
import type { RollContribution, RollSource } from '../protocol';
import { hpHealingFloor, syncDeathState } from './death';
import { syncGeneratedWeapon } from './generated-weapon';
import { companionFeatures, returnCompanion, syncCompanion } from './companion';
import { activeCards, activeCardSources, actorAutomationAvailable, clearBorrowedCard } from './copycat';
import { applyPeriodResourceResets, materializeSharedPools, passiveFoldSession, passiveRollModifierValues, type PassiveFoldSession } from './automation/dispatch';
import { armorCleared, expireForRest, queueLifecycleReports, settleEffects } from './automation/lifecycle';
import { resetAutomationCounters, resetPeriods } from './automation-state';
import { isAutomation, type Step as V2Step } from '../automation/schema';
import { sheetRollEvent, type SheetRollInput } from './sheet-roll-event';
import { migrateVitality } from './vitality';
import { rollSourceFor } from './roll-source';
import { damageRollLabel, notEnoughTrackText, trackCountText } from './texts';
import type { ActionTexts } from './texts';
import { sharedJoin, sharedPlural, sharedText } from './text-catalog';
import type { Automation, Effect as V2Effect } from '../automation/schema';

/** `permanent`: an effect only sheet edit mode removes, reversing its `permanentGrants` (permanent-effect.ts). */
export type Until = 'manual' | 'rest' | 'shortRest' | 'longRest' | 'scene' | 'session' | 'permanent';

/** A number, or a sheet value reference (`@key`, optionally signed) that `evalValue` reads. */
export type ModValue = number | string;

/** A weapon's alternate statistics (Versatile): a separate attack row. */
export interface WeaponProfile {
  label: string;
  trait: TraitName;
  range: string;
  damage: string;
  damageType?: 'phys' | 'magic';
  /** Replaces the weapon's classifiers while used. */
  classifiers?: string[];
}

/** The parts of an action, option or button that its texts' placeholders read (`actionTextVars`). */
export interface ActionTextSource {
  label?: string;
  toggleEffect?: { name: string };
  endEffect?: string;
  selectedAmount?: number;
  dice?: string;
}

/** `result`: outcome of the roll (primary), `feature`: effects of the feature that made the roll, `other`: other features reacting to it. */
export type RollActionSection = 'result' | 'feature' | 'other';

/** A transformation form: an effect with `transformation`. */
export function isTransformationEffect(e: object): boolean {
  const transformation = (e as { transformation?: unknown }).transformation;
  return typeof transformation === 'object' && transformation !== null;
}

/** The label of the character's transformation form (the `transform` step's required `label`), if any. */
export function transformationLabel(c: CharacterSheet): string | undefined {
  const form = c.effects.find(isTransformationEffect);
  return form && ((form as { transformation?: { label?: string } }).transformation?.label ?? '');
}

export function activeFeatures(c: CharacterSheet): Feature[] {
  return [...c.features, ...companionFeatures(c), ...c.effects.filter(e => actorAutomationAvailable(e.sourceActorId)).flatMap(e => effectFeatures(e))];
}

/** The features an effect grants, each with a source: one without its own source carries the effect's name. */
export function effectFeatures(e: Pick<ActiveEffect, 'name' | 'features'>): Feature[] {
  return (e.features ?? []).map(f => typeof f.source === 'string' ? f : { ...f, source: e.name });
}

export function activeWeapons(c: CharacterSheet): Weapon[] {
  const replacement = c.effects.find(e => e.weapon)?.weapon;
  return replacement ? [replacement] : c.activeWeapons;
}

/**
 * A transformation form ends at the last Hit Point (as the host's `DruidEffects.normalize`); every other dependency of an effect
 * (its `while`, its resources' `while`) settles in the effect lifecycle.
 */
export function syncEffectDependencies(c: CharacterSheet): void {
  if (c.hp.slots > 0 && c.hp.on >= c.hp.slots) c.effects = c.effects.filter(e => !isTransformationEffect(e));
  // Effects' `while` conditions and resources' `while` conditions settle here too (the effect lifecycle).
  const settled = settleEffects(c);
  for (const problem of settled.problems) console.warn(`${problem.name}: ${problem.message}`);
  // Consequence lines (Wild Surge's "exceeded 6") are posted by the sheet view (takeLifecycleReports).
  queueLifecycleReports(c, settled.reports);
}

/**
 * An effect instance on a sheet: the effect (its `key`, `stacking`, `automation`,...) without `duration`, plus the
 * instance fields the host and the runtime stamp on it. `weapon` and `features` are stored as the sheet uses them, and
 * `lockedHp` holds the evaluated number.
 */
export interface ActiveEffect extends Partial<Omit<V2Effect, 'duration' | 'name' | 'kind' | 'weapon' | 'features' | 'lockedHp' | 'onlineCondition'>> {
  name: string;
  kind: 'buff' | 'debuff';
  id: string;
  until?: Until;
  source?: string;
  /** The actor that applied the effect (another character's effect follows that actor's automation availability). */
  sourceActorId?: string;
  /** The usage key of the source that applied the effect (`feat:<name>`,...), which names its roll source. */
  sourceKey?: string;
  /** A DM-managed effect (host-stamped): protected from rules and from removal by the player. */
  dmManaged?: boolean;
  /** Manual stat changes recorded on the effect (the Manual override and edit-mode adjustments), reversed on removal. */
  manualChanges?: Partial<Record<ManualStat, number>>;
  /** The Vitality instance's marker (see vitality.ts). */
  vitality?: boolean;
  /** Host-written: the weapon this effect marks Unloaded (Reloading). */
  unloadedWeapon?: string;
  /** Host-written death-move state: the HP the character stays unconscious at, the Spectral form's HP. */
  unconsciousHp?: number;
  spectralHp?: number;
  /** Host-written death-move markers: the holder cannot move; a Life Ward that ends instead of the holder dying. */
  blocksMovement?: boolean;
  lifeWard?: boolean;
  /** Host-read: the effect ends when a short rest takes a long-rest move. */
  consumeLongRestMove?: boolean;
  lockedHp?: number;
  weapon?: Weapon;
  features?: Feature[];
  /** Application-time bindings of an automation effect (evaluated for the applying actor), read as `params`. */
  params?: Record<string, number | boolean | string>;
  hpMaintenance?: number;
  onlineCondition?: { tokenId?: string; id: string; iconId?: string };
  /**
   * The marker of an older host copy (DruidEffects.earthGrant); the host replaces such a copy with a
   * `partyGrant` copy on its next synchronization. Read only so a stored one stays unremovable until then.
   */
  earthAuraGrant?: boolean;
  /**
   * A party grant's copy (`Effect.partyGrant`, PartyGrants.java): the grant it follows (`<holder id>:<grant key>`) and
   * the reason it cannot be removed, which the effects list shows. It ends with the holder's granting effect.
   */
  partyGrantFrom?: string;
  partyGrantDismiss?: string;
  /**
   * The reversal records of the permanent HP/Stress slot grants (`grant.record`) the host committed onto this permanent
   * effect: `slots` added and how much the track's `total` rose. Removing the effect in sheet edit mode reverses them.
   */
  permanentGrants?: { stat: 'hp' | 'stress'; slots: number; total: number }[];
}

const TRAIT_SET = new Set<string>(TRAIT_ORDER);

export interface SheetCondition {
  markedHp?: number;
  feature?: string;
  unmarkedHp?: { min: number; max: number };
  stressFull?: boolean;
}

export function hasFeature(c: CharacterSheet, name: string): boolean {
  return [...activeFeatures(c), ...c.heritage].some(f => f.name === name);
}

/** Overflowing: an armor's `armor.cleared` rules, run on every Armor clear; their report lines, if any. */
export function armorOverflowHope(c: CharacterSheet, requested: number, cleared: number): string | null {
  // An armor's armor.cleared rules (Overflowing), applied on the same Armor clears.
  if (!isAutomation(c.activeArmor?.automation)) return null;
  const lines = armorCleared(c, requested, cleared);
  return lines.length ? lines.join('\n') : null;
}

/** Automation of everything currently contributing passive modifiers. */
export function automationSources(c: CharacterSheet): Automation[] {
  const out: Automation[] = [];
  const add = (a?: Automation) => { if (a) out.push(a); };
  add(c.activeArmor?.automation);
  activeWeapons(c).forEach((w) => add(w.automation));
  activeFeatures(c).forEach((f) => add(f.automation));
  c.heritage.forEach((f) => add(f.automation));
  activeCards(c).forEach((d) => add(d.automation));
  c.inventory.filter((i) => i.qty > 0).forEach((i) => add(i.automation));
  return out;
}

/** Stores the initial values of the shared pools the sheet's sources define and clamps them. */
export function syncResources(c: CharacterSheet): void {
  c.resources ??= {};
  materializeSharedPools(c);
}

export function evalValue(value: ModValue | undefined, c: CharacterSheet): number {
  if (typeof value === 'number') return value;
  if (!value) return 0;
  const m = /^([+-]?)@([\w-]+)$/.exec(value.trim());
  if (!m) return Number(value) || 0;
  const sign = m[1] === '-' ? -1 : 1;
  const key = m[2].toLowerCase();
  let n = 0;
  if (key === 'tier') n = tierOf(c.level);
  else if (key === 'fear') n = currentSession().gmFear;
  else if (key === 'hope') n = c.hope.on;
  else if (key.startsWith('cards_')) n = [...c.loadout, ...c.vault].filter((d) => d.domain.toLowerCase() === key.slice(6)).length;
  else if (key === 'level') n = c.level;
  else if (key === 'proficiency') n = c.proficiency.on;
  else if (key === 'armor_available') n = Math.max(0, c.armorTrack.slots - c.armorTrack.on);
  else if (key === 'armor_score') n = derivedStat(c, 'armorSlots');
  else if (key === 'spellcast') n = c.traits.find((t) => t.spellcast)?.mod ?? 0;
  else if (key === 'total_spellcast') {
    const spellcast = c.traits.find(t => t.spellcast);
    n = spellcast ? traitTotal(c, spellcast.name) : 0;
  } else if (key === 'total_proficiency') n = derivedStat(c, 'proficiency');
  else if (key.startsWith('total_')) {
    const trait = c.traits.find(t => t.name.toLowerCase() === key.slice(6));
    n = trait ? traitTotal(c, trait.name) : 0;
  }
  else {
    const t = c.traits.find((x) => x.name.toLowerCase() === key);
    n = t ? t.mod : c.resources?.[m[2]] ?? Object.entries(c.resources ?? {}).find(([id]) => id.toLowerCase() === key)?.[1] ?? 0;
  }
  return sign * n;
}

function statTotal(c: CharacterSheet, ...stats: string[]): number {
  return sourceStats(c, stats).reduce((n, s) => n + s.value, 0);
}

/**
 * operation stats folded into each sheet stat. Passive source-lifetime grants of HP/Stress slots fold into
 * `hpSlots`/`stressSlots`, and Armor slot grants into the Armor Score (the Armor track's capacity).
 */
const V2_STATS: Readonly<Record<string, readonly string[]>> = { hpSlots: ['hp'], stressSlots: ['stress'], armorScore: ['armorScore', 'armor'] };

/** Memoized derived-value work for one sheet while it cannot change (see `withDerivedValues`). */
interface DerivedScope { fold?: PassiveFoldSession }
const derivedScopes = new WeakMap<CharacterSheet, DerivedScope>();

/**
 * Runs a read-only derived-value computation with one memo scope for the sheet. Nested calls (a modifier reading
 * another derived stat, a breakdown reading several) share it; it ends with the outermost call, so the next call
 * after any sheet change starts fresh. `fn` must not change the sheet.
 */
export function withDerivedValues<T>(c: CharacterSheet, fn: (scope: DerivedScope) => T): T {
  const active = derivedScopes.get(c);
  if (active) return fn(active);
  const scope: DerivedScope = {};
  derivedScopes.set(c, scope);
  try { return fn(scope); } finally { derivedScopes.delete(c); }
}

/**
 * Each active source's contribution to the given stats: its passive `modify`/`grant` operations. A source that cannot be
 * evaluated contributes nothing and carries the problem.
 */
function sourceStats(c: CharacterSheet, stats: readonly string[]): Array<StatSource & { key: string }> {
  const sources = namedSources(c);
  const v2 = sources.flatMap(s => isAutomation(s.auto) ? [s.auto] : []);
  const folded = v2.length ? withDerivedValues(c, scope => (scope.fold ??= passiveFoldSession(c))
    .values(v2, stats.flatMap(stat => V2_STATS[stat] ?? [stat]))) : undefined;
  return sources.map(s => {
    const v2Value = isAutomation(s.auto) ? folded?.get(s.auto) : undefined;
    return { key: s.key, label: s.name, value: v2Value?.value ?? 0, ...(v2Value?.problem ? { problem: v2Value.problem } : {}) };
  });
}

export interface DerivedStats {
  evasion: number;
  armorSlots: number;
  major: number;
  severe: number;
  proficiency: number;
  loadoutMax: number;
}

/** One derived value; computing it reads only the modifiers of that value, so stats may depend on each other. */
export function derivedStat(c: CharacterSheet, stat: keyof DerivedStats): number {
  return withDerivedValues(c, () => derivedStatValue(c, stat));
}

function derivedStatValue(c: CharacterSheet, stat: keyof DerivedStats): number {
  const armor = c.activeArmor;
  switch (stat) {
    case 'evasion': return c.evasion + statTotal(c, 'evasion');
    case 'armorSlots': return Math.max(0, (armor?.score ?? unarmoredBase(c)?.score ?? 0) + statTotal(c, 'armorScore'));
    case 'major': {
      const unarmored = unarmoredBase(c);
      const base = armor ? (armor.major ?? armor.score + 4) : unarmored?.thresholds[0] ?? 0;
      return Math.max(0, base + c.level + statTotal(c, 'thresholds') + statTotal(c, 'majorThreshold'));
    }
    case 'severe': {
      const unarmored = unarmoredBase(c);
      const base = armor ? (armor.severe ?? armor.score * 2 + 7) : unarmored?.thresholds[1] ?? 0;
      return Math.max(0, base + (armor || unarmored ? c.level : c.level * 2) + statTotal(c, 'thresholds') + statTotal(c, 'severeThreshold'));
    }
    case 'proficiency': return Math.max(1, c.proficiency.on + statTotal(c, 'proficiency'));
    case 'loadoutMax': return Math.max(0, 5 + statTotal(c, 'loadoutMax'));
  }
}

/** Evasion, armor slots and damage thresholds from the equipped armor, level and all active modifiers. */
export function derivedStats(c: CharacterSheet): DerivedStats {
  return withDerivedValues(c, () => ({
    evasion: derivedStat(c, 'evasion'),
    armorSlots: derivedStat(c, 'armorSlots'),
    major: derivedStat(c, 'major'),
    severe: derivedStat(c, 'severe'),
    proficiency: derivedStat(c, 'proficiency'),
    loadoutMax: derivedStat(c, 'loadoutMax'),
  }));
}

/**
 * The Proficiency without the sheet's floor of 1 (never below 0): base plus modifiers. A damage option with `outgoingDamage
 * minimumProficiency: 0` scales by it.
 */
export function unflooredProficiency(c: CharacterSheet): number {
  return Math.max(0, c.proficiency.on + withDerivedValues(c, () => statTotal(c, 'proficiency')));
}

/**
 * A source's declarations of one step type: the top-level steps of its unconditional passive rules (where the validator
 * allows weapon and loadout declarations such as `weaponProfile`, `weaponRestriction` and `unarmoredBase`).
 */
function passiveDeclarations<T extends V2Step['type']>(automation: unknown, type: T): Array<Extract<V2Step, { type: T }>> {
  if (!isAutomation(automation)) return [];
  return automation.rules.flatMap(rule => rule.trigger.type === 'passive' && rule.condition === undefined
    ? rule.steps.filter((step): step is Extract<V2Step, { type: T }> => step.type === type) : []);
}

/** A loadout card's unarmored base: its `unarmoredBase` declaration (the validator allows one per source). */
function cardUnarmoredBase(automation: unknown): { score: number; trait: TraitName; thresholdsByTier: Record<string, [number, number]> } | undefined {
  const step = passiveDeclarations(automation, 'unarmoredBase')[0];
  return step && { score: step.score, trait: step.trait as TraitName, thresholdsByTier: step.thresholdsByTier as Record<string, [number, number]> };
}

function unarmoredBase(c: CharacterSheet): { name: string; score: number; thresholds: [number, number] } | undefined {
  if (c.activeArmor) return undefined;
  const source = activeCards(c).find(card => cardUnarmoredBase(card.automation));
  const base = cardUnarmoredBase(source?.automation);
  const thresholds = base?.thresholdsByTier[String(tierOf(c.level))];
  return source && base && thresholds
    ? { name: source.name, score: base.score + traitTotal(c, base.trait), thresholds }
    : undefined;
}

export interface StatSource {
  label: string;
  value: number;
  /** Set on breakdown rows of an automation source whose passive modifiers could not be evaluated (value 0). */
  problem?: string;
}

/** Named sources of passive modifiers (equipped gear, features, loadout cards and active effects). */
function namedSources(c: CharacterSheet): Array<{ key: string; name: string; auto?: unknown; effect?: ActiveEffect; weapon?: CharacterSheet['activeWeapons'][number] }> {
  const effectAutomation = (e: ActiveEffect) => {
    const automation = (e as { automation?: unknown }).automation;
    return isAutomation(automation) ? { auto: automation } : {};
  };
  return [
    ...(c.activeArmor ? [{ key: `armor:${c.activeArmor.name}`, name: c.activeArmor.name, auto: c.activeArmor.automation }] : []),
    ...activeWeapons(c).map((w) => ({ key: `weapon:${w.name}`, name: w.feature ? `${w.name} - ${w.feature.name}` : w.name, auto: w.automation, weapon: w })),
    ...activeFeatures(c).map((f) => ({ key: `feat:${f.name}`, name: f.name, auto: f.automation })),
    ...c.heritage.map((f) => ({ key: `feat:${f.name}`, name: f.name, auto: f.automation })),
    ...activeCards(c).map((d) => ({ key: c.loadout.some(card => card.borrowedCard?.card === d) ? `card:Copycat/${d.name}` : `card:${d.name}`, name: d.name, auto: d.automation })),
    ...c.inventory.filter((i) => i.qty > 0).map((i) => ({ key: `item:${i.name}`, name: i.name, auto: i.automation })),
    ...c.effects.map((e) => ({ key: `effect:${e.id}`, name: e.name, effect: e, ...effectAutomation(e) })),
  ];
}

/** Every non-zero contribution to the given stats, by source name. */
export function statSources(c: CharacterSheet, ...stats: string[]): StatSource[] {
  return withDerivedValues(c, () => sourceStats(c, stats)).filter(s => s.value).map(({ label, value }) => ({ label, value }));
}

/** Breakdown rows of automation sources whose passive modifiers for these stats could not be evaluated. */
export function statProblems(c: CharacterSheet, ...stats: string[]): StatSource[] {
  return withDerivedValues(c, () => sourceStats(c, stats)).filter(s => s.problem).map(({ label, problem }) => ({ label, value: 0, problem }));
}

/** Where evasion, armor slots and the damage thresholds come from, base values first. */
export function statBreakdown(c: CharacterSheet): Record<'evasion' | 'armor' | 'major' | 'severe', StatSource[]> {
  return withDerivedValues(c, () => statBreakdownRows(c));
}

function statBreakdownRows(c: CharacterSheet): Record<'evasion' | 'armor' | 'major' | 'severe', StatSource[]> {
  const armor = c.activeArmor;
  const unarmored = unarmoredBase(c);
  const both = [...statSources(c, 'thresholds'), ...statProblems(c, 'thresholds')];
  const base = (label: string, value: number): StatSource[] => (value ? [{ label, value }] : []);
  const manualEvasion = c.effects.find(isManualOverride)?.manualChanges?.evasion ?? 0;
  return {
    evasion: [{ label: c.className ? `${c.className} base (with level-ups)` : 'Base', value: c.evasion - manualEvasion },
      ...base('Manual override', manualEvasion), ...statSources(c, 'evasion'), ...statProblems(c, 'evasion')],
    armor: [...(armor ? [{ label: armor.name, value: armor.score }] : unarmored ? [{ label: unarmored.name, value: unarmored.score }] : []), ...statSources(c, 'armorScore'), ...statProblems(c, 'armorScore')],
    major: [...base(armor?.name ?? unarmored?.name ?? 'No armor', armor ? (armor.major ?? armor.score + 4) : unarmored?.thresholds[0] ?? 0), { label: `Level ${c.level}`, value: c.level }, ...both, ...statSources(c, 'majorThreshold'), ...statProblems(c, 'majorThreshold')],
    severe: [...base(armor?.name ?? unarmored?.name ?? 'No armor', armor ? (armor.severe ?? armor.score * 2 + 7) : unarmored?.thresholds[1] ?? 0), { label: armor || unarmored ? `Level ${c.level}` : `Level ${c.level} x2`, value: armor || unarmored ? c.level : c.level * 2 }, ...both, ...statSources(c, 'severeThreshold'), ...statProblems(c, 'severeThreshold')],
  };
}

export function traitTotal(c: CharacterSheet, name: TraitName): number {
  const base = c.traits.find((t) => t.name === name)?.mod ?? 0;
  return base + withDerivedValues(c, () => statTotal(c, `trait.${name}`, 'traits'));
}

/** The trait with the highest total; the first in trait order wins a tie. */
export function highestTrait(c: CharacterSheet): TraitName {
  return TRAIT_ORDER.reduce((best, name) => traitTotal(c, name) > traitTotal(c, best) ? name : best);
}

/** Keeps the pip tracks consistent with derived values (armor slots follow the equipped armor). */
export function syncDerived(c: CharacterSheet): DerivedStats {
  migrateVitality(c);
  syncCompanion(c);
  syncEffectDependencies(c);
  syncDeathState(c);
  syncGeneratedWeapon(c);
  syncResources(c);
  reconcileCapacity(c);
  const d = derivedStats(c);
  c.armorTrack.slots = Math.min(c.armorTrack.total, d.armorSlots);
  c.armorTrack.on = Math.min(c.armorTrack.on, c.armorTrack.slots);
  return d;
}

/** Applies hpSlots/stressSlots modifiers as a tracked delta so expiry restores the exact base capacity. */
function reconcileCapacity(c: CharacterSheet): void {
  for (const kind of ['hp', 'stress'] as const) {
    const applied = c.capacityApplied?.[kind] ?? 0;
    const delta = statTotal(c, `${kind}Slots`) - applied;
    if (!delta) continue;
    const track = c[kind];
    const floor = kind === 'hp' ? Math.max(1, hpHealingFloor(c)) : 1;
    const target = Math.max(Math.min(floor, track.slots), Math.min(track.total, track.slots + delta));
    c.capacityApplied = { hp: c.capacityApplied?.hp ?? 0, stress: c.capacityApplied?.stress ?? 0 };
    c.capacityApplied[kind] = applied + (target - track.slots);
    track.slots = target;
    track.on = Math.min(track.on, track.slots);
    if (!c.capacityApplied.hp && !c.capacityApplied.stress) delete c.capacityApplied;
  }
}

export type ManualStat = 'hp' | 'stress' | 'proficiency' | 'evasion' | `trait.${TraitName}`;
export const MANUAL_OVERRIDE_SOURCE = 'manual:armor-slots';
/** The Manual override's effect key (stacking identity, stored on sheets); a machine key, kept as saved sheets have it. */
export const MANUAL_OVERRIDE_KEY = 'Manual override';
/** The Manual override's shown effect name (display text; the effect is identified by its source, never by this name). */
const MANUAL_OVERRIDE_NAME = 'Manual override';

export function isManualOverride(effect: ActiveEffect): boolean {
  return effect.source === MANUAL_OVERRIDE_SOURCE;
}

let manualCounter = 0;

/**
 * The sheet's Manual override, created on first use as an effect instance: its Armor adjustment is a passive `modify`, its recorded edits stay in `manualChanges`.
 */
function manualOverride(c: CharacterSheet): ActiveEffect {
  const existing = c.effects.find(isManualOverride);
  if (existing) return existing;
  const effect = { id: `e${Date.now().toString(36)}${manualCounter++}`, key: MANUAL_OVERRIDE_KEY, name: MANUAL_OVERRIDE_NAME, kind: 'buff',
    stacking: 'replaceKey', automation: { rules: [] }, until: 'manual', source: MANUAL_OVERRIDE_SOURCE } as unknown as ActiveEffect;
  c.effects.push(effect);
  return effect;
}

type ManualRules = { rules: Array<{ id: string; trigger: { type: string }; steps: Array<{ type: string; stat?: unknown; value?: unknown }> }> };

/** The Manual override's Armor adjustment: the passive `modify` of armorScore of its automation. */
function manualArmor(effect: ActiveEffect): number {
  const automation = (effect as { automation?: ManualRules }).automation;
  return (automation?.rules ?? []).flatMap(rule => rule.trigger.type === 'passive' ? rule.steps : [])
    .filter(step => step.type === 'modify' && step.stat === 'armorScore').reduce((sum, step) => sum + Number(step.value), 0);
}

/** Sets the Manual override's Armor adjustment (a new automation object, so nothing cached for the previous one is reused). */
function setManualArmor(effect: ActiveEffect, value: number): void {
  (effect as { automation?: unknown }).automation = { rules: value ? [{ id: 'modifiers-0', trigger: { type: 'passive' },
    steps: [{ type: 'modify', stat: 'armorScore', value }] }] : [] };
}

function updateManualOverride(c: CharacterSheet, effect: ActiveEffect): void {
  const changes = Object.entries(effect.manualChanges ?? {}).filter(([, value]) => value);
  const armor = manualArmor(effect);
  const rows = [...changes.map(([key, value]) => `${key.startsWith('trait.') ? `${key.slice(6)} base trait` : key === 'hp' ? 'HP slots' : key === 'stress' ? 'Stress slots' : key === 'evasion' ? 'Evasion' : 'Proficiency'}: ${signed(value!)}`),
    ...(armor ? [`Armor slots: ${signed(armor)}`] : [])];
  effect.name = MANUAL_OVERRIDE_NAME;
  effect.kind = 'buff';
  effect.until = 'manual';
  effect.text = rows.join('\n');
  if (!rows.length) c.effects = c.effects.filter(item => item !== effect);
}

function manualBase(c: CharacterSheet, stat: ManualStat): number {
  if (stat === 'hp' || stat === 'stress') return c[stat].slots;
  if (stat === 'proficiency') return c.proficiency.on;
  if (stat === 'evasion') return c.evasion;
  return c.traits.find(trait => `trait.${trait.name}` === stat)!.mod;
}

function writeManualBase(c: CharacterSheet, stat: ManualStat, value: number): void {
  if (stat === 'hp' || stat === 'stress') {
    const track = c[stat];
    track.slots = Math.max(stat === 'hp' ? hpHealingFloor(c) : 0, Math.min(track.total, value));
    track.on = Math.min(track.on, track.slots);
  } else if (stat === 'proficiency') c.proficiency.on = Math.max(0, Math.min(c.proficiency.slots, value));
  else if (stat === 'evasion') c.evasion = value;
  else c.traits.find(trait => `trait.${trait.name}` === stat)!.mod = value;
}

export function setManualStat(c: CharacterSheet, stat: ManualStat, value: number): void {
  const previous = manualBase(c, stat);
  writeManualBase(c, stat, value);
  const change = manualBase(c, stat) - previous;
  if (!change) return;
  const effect = manualOverride(c);
  effect.manualChanges ??= {};
  effect.manualChanges[stat] = (effect.manualChanges[stat] ?? 0) + change;
  if (!effect.manualChanges[stat]) delete effect.manualChanges[stat];
  updateManualOverride(c, effect);
}

export function removeManualOverride(c: CharacterSheet, effect: ActiveEffect): void {
  if (!isManualOverride(effect) || !c.effects.includes(effect)) return;
  for (const [stat, adjustment] of Object.entries(effect.manualChanges ?? {}) as Array<[ManualStat, number]>)
    writeManualBase(c, stat, manualBase(c, stat) - adjustment);
  c.effects = c.effects.filter(item => item !== effect);
  syncDerived(c);
}

/** Manual Armor capacity stays additive to equipment and buffs, including on older hosts. */
export function setTrackSlots(c: CharacterSheet, kind: 'hp' | 'stress' | 'armor', slots: number): void {
  const track = kind === 'armor' ? c.armorTrack : c[kind];
  const floor = kind === 'hp' ? hpHealingFloor(c) : 0;
  slots = Math.max(floor, Math.min(track.total, slots));
  if (kind === 'armor') {
    const effect = manualOverride(c);
    setManualArmor(effect, 0);
    setManualArmor(effect, slots - derivedStats(c).armorSlots);
    updateManualOverride(c, effect);
    syncDerived(c);
  } else setManualStat(c, kind, slots);
}

export interface RollBonus {
  value: number;
  dice: string[];
  names: string[];
  contributions: RollContribution[];
  /** Automation sources whose passive roll modifiers could not be evaluated; they contribute nothing and are shown to the roller. */
  problems?: Array<{ label: string; problem: string }>;
}

export function rollTargets(targets: string[], reaction: boolean): string[] {
  return [reaction ? 'reaction' : 'action', ...targets.filter((target) => target !== 'action' && target !== 'reaction')];
}

/** Collects roll modifiers matching any of the targets (for example ['attack', 'trait:Finesse']). */
export function rollBonus(c: CharacterSheet, targets: string[], weapon?: CharacterSheet['activeWeapons'][number], _withConsumables = true,
  event?: Pick<SheetRollInput, 'tags' | 'rollSource'>): RollBonus {
  const out: RollBonus = { value: 0, dice: [], names: [], contributions: [] };
  const add = (name: string, v: number, dice: string | undefined, key: string) => {
    out.value += v;
    if (dice) out.dice.push(dice);
    out.names.push(`${name} ${dice ? signedDice(dice) : v >= 0 ? `+${v}` : v}`);
    out.contributions.push({ label: name.slice(0, 120), expression: `${v}${dice ? signedDice(dice) : ''}`,
      rollSource: rollSourceFor(c, key) });
  };
  const sources = namedSources(c);
  // The passive roll modifiers of every active source, evaluated for this roll with the same fold session as stats.
  const v2 = sources.flatMap(s => isAutomation(s.auto) ? [s.auto] : []);
  const folded = v2.length ? withDerivedValues(c, () => {
    const roll = sheetRollEvent(c, { tags: event?.tags ?? targets, ...weapon && { weapon }, ...event?.rollSource && { rollSource: event.rollSource } });
    return passiveRollModifierValues(c, v2, roll.roll, roll.meta);
  }) : undefined;
  const takeV2 = (s: { name: string; key: string; auto?: unknown }) => {
    const value = isAutomation(s.auto) ? folded?.get(s.auto) : undefined;
    if (value?.problem) (out.problems ??= []).push({ label: s.name, problem: value.problem });
    // Each passive roll modifier names its breakdown line (`texts.applied`).
    for (const term of value?.terms ?? []) add(term.label, term.value, term.dice, s.key);
  };
  // Active effects first, then equipped gear, features, heritage, cards and items (the order the breakdown lists contributions in).
  for (const s of sources) if (s.effect) takeV2(s);
  for (const s of sources) if (!s.effect) takeV2(s);
  return out;
}

/** Alternate statistics and attack-linked die changes are copies of the equipped weapon with the same name and slot. */
export function sameWeapon(a: Weapon | undefined, b: Weapon | undefined): boolean {
  return !!a && !!b && (a === b || a.name === b.name && a.slot === b.slot);
}

/** A weapon's alternate statistics: the `weaponProfile` declarations of its automation (Versatile). */
export function weaponProfiles(w: Weapon): WeaponProfile[] {
  return passiveDeclarations(w.automation, 'weaponProfile').map(step => ({ label: step.label, trait: step.trait as TraitName,
    range: step.range, damage: diceText(step.damage), ...step.damageType && { damageType: step.damageType },
    ...step.classifiers && { classifiers: [...step.classifiers] } }));
}

/** Weapon damage text of a literal automation dice value (`{count: 1, sides: 8, bonus: 3}` is `d8+3`). */
function diceText(dice: { count: unknown; sides: unknown; bonus?: unknown }): string {
  const count = Number(dice.count), bonus = Number(dice.bonus ?? 0);
  return `${count === 1 ? '' : count}d${Number(dice.sides)}${bonus > 0 ? `+${bonus}` : bonus < 0 ? bonus : ''}`;
}

/** The weapon as used with one of its alternate statistics; unknown labels return the weapon itself. */
export function weaponWithProfile(w: Weapon, label?: string): Weapon {
  const profile = label ? weaponProfiles(w).find(p => p.label === label) : undefined;
  return profile ? { ...w, trait: profile.trait, range: profile.range, damage: profile.damage,
    damageType: profile.damageType ?? w.damageType, profile: profile.label,
    ...profile.classifiers && { classifiers: profile.classifiers } } : w;
}

/** The SRD throwing rule's attack: a throw rolls Finesse at a target within Very Close range. */
export const THROWN_TRAIT: TraitName = 'Finesse';
export const THROWN_RANGE = 'Very Close';

/**
 * Whether the sheet offers the weapon's Throw attack: a throwable Melee weapon (`weapon.throwable`). At any other range the throw
 * (Very Close) would reach no farther than the weapon's own attack, so it is never better.
 */
export function canThrow(w: Weapon): boolean {
  return !!w.throwable && !w.generated && w.range === 'Melee';
}

/** The weapon as thrown (`weapon.throwable`): its own damage with Finesse at Very Close range; rolls carry the `thrown` tag. */
export function thrownWeapon(w: Weapon): Weapon {
  return { ...w, trait: THROWN_TRAIT, range: THROWN_RANGE, thrown: true };
}

/**
 * The weapon a roll names, after its profile or throw: an active weapon, or for a thrown roll (its `thrown` tag) also the
 * throwable weapon the throw moved to carried equipment.
 */
export function rollWeaponNamed(c: CharacterSheet, name: string, attack?: { profile?: string; thrown?: boolean }): Weapon | undefined {
  const found = activeWeapons(c).find(w => w.name === name) ?? (attack?.thrown ? c.carriedWeapons.find(w => w.throwable && w.name === name) : undefined);
  if (!found) return undefined;
  return attack?.thrown && found.throwable ? thrownWeapon(found) : weaponWithProfile(found, attack?.profile);
}

/** Why the weapon cannot attack right now: the host's Unloaded effect (Reloading), a `weaponRestriction` (Pompous). */
export function weaponAttackBlocker(c: CharacterSheet, w: Weapon): string | null {
  const unloaded = c.effects.find(e => e.unloadedWeapon === w.name);
  if (unloaded) return sharedText('blocked.unloaded', { weapon: w.name });
  for (const requirement of passiveDeclarations(w.automation, 'weaponRestriction')) {
    const value = traitTotal(c, requirement.trait as TraitName);
    if (requirement.max !== undefined && value > requirement.max) return `Requires ${requirement.trait} ${signed(requirement.max)} or lower (currently ${signed(value)}).`;
    if (requirement.min !== undefined && value < requirement.min) return `Requires ${requirement.trait} ${signed(requirement.min)} or higher (currently ${signed(value)}).`;
  }
  return null;
}

/**
 * The sheet order of roll sources (equipped armor, weapons, features, heritage, cards, items with quantity, then effects): the
 * order a roll lists its automation options and contributions in. A source listed twice matches its own automation first.
 */
export function rollOptionSourceIndex(c: CharacterSheet, _targets: readonly string[], candidate: { key: string; automation?: object }): number {
  const sources: Array<{ key: string; auto?: unknown }> = [
    ...(c.activeArmor ? [{ key: `armor:${c.activeArmor.name}`, auto: c.activeArmor.automation }] : []),
    ...activeWeapons(c).map(w => ({ key: `weapon:${w.name}`, auto: w.automation })),
    ...activeFeatures(c).map(f => ({ key: `feat:${f.name}`, auto: f.automation })),
    ...c.heritage.map(f => ({ key: `feat:${f.name}`, auto: f.automation })),
    ...activeCardSources(c),
    ...c.inventory.filter(i => i.qty > 0).map(i => ({ key: `item:${i.name}`, auto: i.automation })),
    ...c.effects.filter(e => actorAutomationAvailable(e.sourceActorId)).map(e => ({ key: `effect:${e.id}`, auto: (e as { automation?: unknown }).automation })),
  ];
  const key = candidate.key.replace(/:roll:[^:]+$/, '');
  const exact = sources.findIndex(source => source.key === key && source.auto !== undefined && source.auto === candidate.automation);
  if (exact >= 0) return exact;
  const fallback = sources.findIndex(source => source.key === key);
  return fallback < 0 ? Number.MAX_SAFE_INTEGER : fallback;
}

/** The name a feature row's rolls show as their origin: its entry's, else its source as written. */
export function featureRollOrigin(c: CharacterSheet, f: Feature): string {
  const origin = featureOrigin(f);
  if (origin?.kind === 'hope') return c.className || f.source;
  if (origin?.kind === 'multiclass') return origin.subclass || origin.name || f.source;
  return origin?.name ?? f.source;
}

/** Variables available to action texts. Undefined values leave their placeholder literal. */
export function actionTextVars(parts: { actor?: string; source?: string; origin?: string; action?: ActionTextSource }): TextVars {
  const action = parts.action;
  return { actor: parts.actor, source: parts.source, origin: parts.origin, label: action?.label,
    amount: action?.selectedAmount, dice: action?.dice, effect: action?.toggleEffect?.name ?? action?.endEffect };
}

/**
 * Mitigation row parts: the bold feature name (`texts.name`) and the short description shown after it (`texts.option`), both
 * required.
 */
export function optionRowParts(s: { source: string; origin?: string; option: { id?: string; label: string; texts?: ActionTexts } }): { name: string; text: string } {
  const vars = actionTextVars({ source: s.source, origin: s.origin, action: s.option });
  const { name, option } = s.option.texts ?? {};
  if (!name || !option) throw new Error(`Mitigation option "${s.option.id ?? s.option.label}" has no texts.${name ? 'option' : 'name'}`);
  return { name: formatText(name, vars), text: formatText(option, vars) };
}

/** Sheet/chat button text: the configured template followed by the automatic cost. */
export function actionButtonText(template: string, vars: TextVars, cost: string): string {
  const text = formatText(template, vars);
  return cost ? sharedText('cost.withCost', { text, cost }) : text;
}

/** Disabled-button tooltip: the configured prefix followed by the specific blocker. */
export function blockedTitle(action: { texts?: ActionTexts }, blocker: string, vars: TextVars): string {
  return action.texts?.blocked ? sharedText('blocked.withPrefix', { prefix: formatText(action.texts.blocked, vars), reason: blocker }).trim() : blocker;
}

/**
 * Doubles the damage roll for the selected doubling options (`outgoingDamage multiplier: 2`): `label` is each option's applied
 * label, `doubled` its doubling entry's label (`texts.doubled`). Every contribution carries the doubling marker
 * (`RollContribution.doublingOption`) the host resolves the doubled roll by.
 */
export function damageRollFormula(expression: string, contributions: RollContribution[],
  doubling: readonly { label: string; doubled: string }[] = []): { expression: string; contributions: RollContribution[] } {
  if (!doubling.length) return { expression, contributions };
  const notes = doubling.map(({ label }) => ({ label, impact: sharedText('damage.note.doubleRolled') }));
  const marker = { label: doubling[0].doubled, options: doubling.map(({ label }) => label) };
  return {
    expression: `(${expression})*2`,
    contributions: contributions.map((part) => ({ ...part, expression: `(${part.expression})*2`, notes: [...(part.notes ?? []), ...notes],
      doublingOption: marker })),
  };
}

/** Replace one positive die with its maximum without rolling it. */
export function maximizeDamageDie(expression: string, index: number): string {
  let offset = 0;
  let changed = false;
  const result = expression.replace(/([+-]?)(\d*)d(\d+)(?:kh(\d+))?/gi, (term, sign: string, countText: string, sidesText: string, keptText: string | undefined) => {
    const count = Number(countText || 1), sides = Number(sidesText), kept = keptText ? Number(keptText) : count;
    const selected = index >= offset && index < offset + count;
    offset += count;
    if (!selected) return term;
    if (sign === '-' || kept < 1) throw new Error('This damage die cannot be maximized.');
    changed = true;
    const remaining = count - 1;
    const keptRemaining = kept - 1;
    return `${sign}${remaining ? `${remaining}d${sides}${keptRemaining < remaining ? `kh${keptRemaining}` : ''}+` : ''}${sides}`;
  });
  if (!changed) throw new Error('Choose an available damage die.');
  return result;
}

export function maximizableDamageDice(expression: string): Array<{ index: number; sides: number }> {
  const dice: Array<{ index: number; sides: number }> = [];
  let offset = 0;
  for (const match of expression.matchAll(/([+-]?)(\d*)d(\d+)(?:kh(\d+))?/gi)) {
    const count = Number(match[2] || 1), sides = Number(match[3]), kept = match[4] ? Number(match[4]) : count;
    if (match[1] !== '-' && kept > 0) {
      for (let i = 0; i < count; i++) dice.push({ index: offset + i, sides });
    }
    offset += count;
  }
  return dice;
}

export function signedDice(dice: string): string {
  const negative = dice.startsWith('-');
  const unsigned = negative ? dice.slice(1) : dice;
  return `${negative ? '-' : '+'}${unsigned.startsWith('d') ? `1${unsigned}` : unsigned}`;
}

/** A roll option's Experience cost replacement (Adept: Stress instead of Hope, a multiplied modifier). */
export interface ExperienceCost { resource: 'stress'; multiplier: number }

/** Roll tag of a roll that used one of the character's own Experiences (not a companion's), read by `on: "experience"` triggers. */
export const EXPERIENCE_ROLL_TAG = 'experience';

export function experienceResource(replacements: readonly ExperienceCost[] = []): 'hope' | 'stress' {
  return replacements[0]?.resource ?? 'hope';
}

export function experienceModifier(mod: number, replacements: readonly ExperienceCost[] = []): number {
  return mod * (replacements[0]?.multiplier ?? 1);
}

/**
 * Which of a roll's chosen Experiences (their modifiers, in chosen order) a cost replacement applies to: the highest modifier,
 * the first of equal ones, because the replacement multiplies it. -1 without a replacement or an Experience.
 */
export function replacedExperience(mods: readonly number[], replacements: readonly ExperienceCost[] = []): number {
  if (!replacements.length || !mods.length) return -1;
  return mods.reduce((best, mod, i) => mod > mods[best] ? i : best, 0);
}

/** What a roll's `count` Experiences cost: 1 Hope each, except 1 Stress for the one a replacement applies to. */
export function experienceSpend(count: number, replacements: readonly ExperienceCost[] = []): { hope: number; stress: number } {
  const replaced = replacements.length && count > 0 ? 1 : 0;
  return { hope: count - replaced, stress: replaced };
}

/**
 * Why the roll's own costs cannot be paid: the spend of its `experiences` chosen Experiences (see {@link experienceSpend}) plus
 * the track costs of the selected automation options; null when they can.
 */
export function rollCostBlocker(c: CharacterSheet, costs: Readonly<Record<string, number>>, experiences: number,
  replacements: readonly ExperienceCost[] = []): string | null {
  if (replacements.length && !experiences) return sharedText('rollDialog.blocked.experienceReplacementNoExperience');
  if (replacements.length > 1) return sharedText('rollDialog.blocked.experienceReplacementOne');
  const total: Record<string, number> = { ...costs };
  const spend = experienceSpend(experiences, replacements);
  if (spend.hope) total.hope = (total.hope ?? 0) + spend.hope;
  if (spend.stress) total.stress = (total.stress ?? 0) + spend.stress;
  for (const [res, n] of Object.entries(total)) {
    if (!Number.isFinite(n) || n < 0) return sharedText('blocked.invalidCost', { resource: res });
    const t = res === 'hp' ? c.hp : res === 'stress' ? c.stress : res === 'hope' ? c.hope : res === 'armor' ? c.armorTrack : undefined;
    if (!t) continue;
    if (res === 'hope' ? t.on < n : t.on + n > t.slots) return notEnoughTrackText(res);
  }
  return null;
}

/** Pays one Experience of a roll once it was sent (1 Hope, or 1 Stress with a replacement), unless it was refunded. */
export function payExperience(c: CharacterSheet, replacements: readonly ExperienceCost[] = []): void {
  if (experienceResource(replacements) === 'stress') c.stress.on++;
  else c.hope.on--;
}

/** The dice an Experience refund roll throws for its dice text ("1d6", "2d4+1"): one entry per die, its sides. */
export function experienceRefundSides(dice: string): number[] {
  return [...dice.toLowerCase().replace(/\s/g, '').matchAll(/(\d*)d(\d+)/g)]
    .flatMap(m => Array.from({ length: m[1] ? Number(m[1]) : 1 }, () => Number(m[2])));
}

/** Totals refund dice texts from faces thrown before (`experienceRefundSides`, in order); local dice once they run out. */
export function thrownRefundRoll(faces: readonly number[]): DiceRoll {
  let next = 0;
  return expression => {
    let total = 0;
    for (const m of expression.toLowerCase().replace(/\s/g, '').matchAll(/([+-]?)(?:(\d*)d(\d+)|(\d+))/g)) {
      const sign = m[1] === '-' ? -1 : 1;
      if (m[3]) for (let i = 0; i < (m[2] ? Number(m[2]) : 1); i++)
        total += sign * (faces[next++] ?? rollLocal(`d${m[3]}`));
      else total += sign * Number(m[4]);
    }
    return total;
  };
}

export function experienceRefundResult(name: string, rule: { dice: string; min: number },
  roll: DiceRoll = rollLocal, additional: readonly ExperienceCost[] = []):
  { refunded: boolean; contribution: RollContribution } {
  const result = roll(rule.dice);
  const refunded = result >= rule.min;
  const resource = sharedPlural(experienceResource(additional) === 'stress' ? 'track.stress' : 'track.hope', 1);
  return { refunded, contribution: {
    label: `${name}: ${rule.dice} = ${result}`.slice(0, 120), expression: '0',
    notes: [{ label: sharedText('roll.note.experienceCost'), impact: sharedText(refunded ? 'roll.note.experienceRefunded' : 'roll.note.experienceSpent', { resource }) }],
  } };
}

export function traitContributions(c: CharacterSheet, name: TraitName): RollContribution[] {
  return [
    { label: `${name} trait`, expression: String(c.traits.find((t) => t.name === name)?.mod ?? 0) },
    // Each modifying source names itself on hover in the chat breakdown, as roll bonus rows do.
    ...withDerivedValues(c, () => sourceStats(c, [`trait.${name}`, 'traits'])).filter(s => s.value).map((s) => {
      const rollSource = rollSourceFor(c, s.key);
      return { label: s.label.slice(0, 120), expression: String(s.value), ...(rollSource && { rollSource }) };
    }),
  ];
}

export function damageContributions(c: CharacterSheet, weapon: CharacterSheet['activeWeapons'][number], bonus: RollBonus, proficiencyBonus = 0, extra: readonly ExtraDamagePool[] = []): RollContribution[] {
  const label = weapon.generated === 'feature' ? damageRollLabel(weapon.name) : sharedText('damage.rollLabel', { label: weapon.name });
  const proficiency = derivedStats(c).proficiency + proficiencyBonus;
  const pool = damagePool(weapon, extra);
  const applies = (p: ExtraDamagePool) => !p.proficiencyOnly || !weapon.fixedDice;
  const own = featureWeaponPool(weapon);
  const additions = !pool?.dropLowest && /^(?:\d*d\d+\+)*\d*d\d+(?:[+-]\d+)?$/i.test(weapon.damage.replace(/\s/g, '')) ? [
    ...(own?.extraDice ? [{ label: weapon.feature?.name ?? weapon.name, count: own.extraDice, rollSource: rollSourceFor(c, `weapon:${weapon.name}`) }] : []),
    ...extra.filter(p => p.extraDice && applies(p)).map(p => ({ label: p.label, count: p.extraDice, rollSource: p.rollSource })),
  ] : [];
  const base = damageExpression(weapon.damage, proficiency, { ...bonus, value: 0, dice: [] },
    additions.length ? { ...pool!, extraDice: 0 } : pool, weapon.fixedDice);
  const parts = /^((?:\d+d\d+(?:kh\d+)?\+)*\d+d\d+(?:kh\d+)?)([+-]\d+)?$/i.exec(base);
  const sources = statSources(c, 'proficiency');
  const raw = c.proficiency.on + sources.reduce((n, s) => n + s.value, 0);
  const diceCount = (n: number) => sharedPlural('damage.breakdown.dice', Math.abs(n), { count: `${n >= 0 ? '+' : ''}${n}` });
  const notes = [
    { label: sharedText('damage.breakdown.baseProficiency'), impact: sharedPlural('damage.breakdown.dice', c.proficiency.on, { count: c.proficiency.on }) },
    ...(proficiencyBonus ? [{ label: sharedText('damage.breakdown.linkedProficiency'), impact: diceCount(proficiencyBonus) }] : []),
    ...sources.map((s) => ({ label: s.label.slice(0, 120), impact: diceCount(s.value) })),
    ...extra.filter(p => !additions.length && applies(p) && (p.extraDice || p.dropLowest)).map(p => ({
      label: p.label.slice(0, 120), impact: sharedText('damage.breakdown.extraPool', { extra: p.extraDice, drop: p.dropLowest }),
    })),
    ...(raw < 1 ? [{ label: sharedText('damage.breakdown.minimumProficiency'), impact: diceCount(1 - raw) }] : []),
    ...(weapon.profile ? [{ label: weapon.profile, impact: sharedText('damage.breakdown.profile', { trait: weapon.trait, range: weapon.range, damage: weapon.damage }).slice(0, 120) }] : []),
    ...(weapon.dieOverride ? [{ label: sharedText('damage.breakdown.attackOption'), impact: sharedText('damage.breakdown.dieOverride', { die: weapon.dieOverride }) }] : []),
  ];
  return [
    { label: sharedText('damage.breakdown.proficiency', { label, proficiency }).slice(0, 120), expression: parts?.[1] ?? base, rollSource: rollSourceFor(c, `weapon:${weapon.name}`), notes },
    ...(parts?.[2] ? [{ label: sharedText('damage.breakdown.bonus', { label }).slice(0, 120), expression: parts[2], rollSource: rollSourceFor(c, `weapon:${weapon.name}`) }] : []),
    ...additions.map(addition => ({
      label: addition.label.slice(0, 120),
      expression: [...weapon.damage.matchAll(/\d*d(\d+)/gi)].map(match => `${addition.count}d${match[1]}`).join('+'),
      rollSource: addition.rollSource,
    })),
    ...bonus.contributions,
  ];
}

export type RestKind = 'short' | 'long';

/** Expires effects and refreshes limited-use abilities for a rest. */
/** Returns the report lines of the effect.expired consequences of the effects the rest ended. */
export function applyRest(c: CharacterSheet, kind: RestKind, keep?: ReadonlySet<string>): string[] {
  for (const card of [...c.loadout, ...c.vault]) clearBorrowedCard(c, card);
  if (kind === 'long') returnCompanion(c);
  syncResources(c);
  // Automation resources' `loss` first: before the rest ends effects (Wild Surge's zeroing, effect.expired consequences).
  if (kind === 'long') applyPeriodResourceResets(c, new Set(), true);
  const expiring: Until[] = kind === 'long' ? ['rest', 'shortRest', 'longRest', 'scene'] : ['shortRest', 'rest', 'scene'];
  // The effects this rest ends by their duration run their effect.expired consequences first (Wild Surge).
  // Effects the rest itself created (`keep`, a rest move's) last until the next rest: neither expired nor ended now.
  const reports = expireForRest(c, expiring, keep);
  c.effects = c.effects.filter((e) => keep?.has(e.id) || !expiring.includes(e.until ?? 'manual'));
  reconcileCapacity(c);
  // Automation sources: their resources' `reset`, then their counters.
  const periods = resetPeriods(kind === 'long' ? 'longRest' : 'shortRest');
  applyPeriodResourceResets(c, periods, false);
  resetAutomationCounters(c, periods);
  // The saved `usage` entries of the refreshed periods go too: a migrated sheet keeps them, and the state sync seeds automation counters
  // from them (automation-state.ts), so a left entry would spend the refreshed counter again (the host clears them alike).
  for (const key of Object.keys(c.usage)) {
    const per = c.usage[key].per;
    if (per === 'shortRest' || per === 'rest' || per === 'scene' || (kind === 'long' && per === 'longRest')) delete c.usage[key];
  }
  return reports;
}

/** Player-facing reason an exhausted limited-use ability is blocked (texts.ts). */
export { noUsesLeftText } from './texts';
import { trackNoun } from '../automation/text-source';

export function costText(cost?: Partial<Record<string, ModValue>>, c?: CharacterSheet): string {
  if (!cost) return '';
  const parts: string[] = [];
  for (const [res, value] of Object.entries(cost)) {
    if (value === undefined) continue;
    const n = c ? evalValue(value, c) : value;
    if (n) parts.push(typeof n === 'number' ? trackCountText(res, n) : sharedText('cost.part', { amount: n, resource: trackNoun(res, 2) }));
  }
  return parts.join(sharedJoin('cost.join'));
}

export type DiceRoll = (expression: string, clearingResource?: string) => number;

/**
 * The default of rule code that rolls (rests, damage, a companion's rescue): its caller must pass the action's physical dice
 * (`rollPhysically`) or a preview's stand-in, so a die that would be rolled without either fails instead of rolling unseen.
 */
export const unrolledDice: DiceRoll = (expression) => {
  throw new Error(`The dice ${expression} were not rolled physically.`);
};

/**
 * A local dice roller for expressions such as "1d4+1", for tests only: a real action's dice are thrown physically
 * (physical-dice.ts `rollPhysically`) and a preview uses a stand-in (`previewRolls`).
 */
export const rollLocal: DiceRoll = (expression) => {
  let total = 0;
  for (const m of expression.toLowerCase().replace(/\s/g, '').matchAll(/([+-]?)(?:(\d*)d(\d+)|(\d+))/g)) {
    const sign = m[1] === '-' ? -1 : 1;
    if (m[3]) {
      const count = m[2] ? Number(m[2]) : 1;
      for (let i = 0; i < count; i++) total += sign * (1 + Math.floor(Math.random() * Number(m[3])));
    } else total += sign * Number(m[4]);
  }
  return total;
};

/** A weapon's damage dice pool: the `damageRules` that apply to it (`ExtraDamagePool`) and a feature weapon's own extra dice. */
export interface DamagePool { extraDice: number; dropLowest: number; maximumOnes?: boolean; proficiencyOnly?: boolean;
  /** The label of the damage rules that set `maximumOnes`, which the host's breakdown note names. */
  maximumOnesLabel?: string;
  /** Host damage rule: damage dice showing 1 count as this value (Serrated 8, Self-Correcting 6). */
  onesAs?: number;
  /** Host damage rule: roll one die of this size for each kept damage die showing 1 and add it (Rampage d10). */
  onesBonus?: number;
  /** Host damage rule: each maximum face rolls one more die; `repeat` lets the new dice trigger again (Brutal/Recursive). */
  explode?: 'once' | 'repeat';
  /** Feature name shown in the damage breakdown for the host rules. */
  label?: string }

/** Parses a weapon damage string like "d8+1" or "1d10+2" against the proficiency (dice count). */
export function damageExpression(damage: string, proficiency: number, extra: RollBonus, pool?: DamagePool, fixed = false): string {
  let e = damage.replace(/\s/g, '');
  if (/^(?:\d*d\d+\+)*\d*d\d+(?:[+-]\d+)?$/i.test(e)) {
    e = e.replace(/(\d*)d(\d+)/gi, (_term, count: string, sides: string) => {
      const n = (fixed ? Number(count || 1) : proficiency) + (pool?.extraDice ?? 0);
      return `${n}d${sides}${pool?.dropLowest ? `kh${n - pool.dropLowest}` : ''}`;
    });
  }
  if (extra.value) e += extra.value > 0 ? `+${extra.value}` : `${extra.value}`;
  for (const d of extra.dice) e += signedDice(d);
  return e;
}

/** A damage pool contributed by automation `damageRules`, labelled for the breakdown. */
export type ExtraDamagePool = DamagePool & { label: string; rollSource?: RollSource };

/**
 * The extra dice of a feature weapon the sheet builds for a `requestDamage` (`generated: "feature"`, an in-memory weapon that is
 * never saved): its `featureExtraDice` ride on the built weapon.
 */
function featureWeaponPool(weapon: Weapon): DamagePool | undefined {
  return weapon.generated === 'feature' && weapon.featureExtraDice ? { extraDice: weapon.featureExtraDice, dropLowest: 0 } : undefined;
}

/** The weapon's combined damage pool: a feature weapon's own extra dice and the `damageRules` pools that apply to it (`extra`). */
export function damagePool(weapon: CharacterSheet['activeWeapons'][number], extra: readonly ExtraDamagePool[] = []): DamagePool | undefined {
  const own = featureWeaponPool(weapon);
  const pools = [...own ? [own] : [], ...extra].filter(p => !p.proficiencyOnly || !weapon.fixedDice);
  if (!pools.length) return undefined;
  const rule = pools.find(p => p.onesAs || p.explode || p.onesBonus);
  // The host's maximum-ones note is labelled by the damage rules that set it (the step's label).
  const maximumOnesLabel = extra.find(p => p.maximumOnes && pools.includes(p))?.label;
  return { extraDice: pools.reduce((n, p) => n + (p.extraDice ?? 0), 0), dropLowest: pools.reduce((n, p) => n + (p.dropLowest ?? 0), 0),
    maximumOnes: pools.some(p => p.maximumOnes),
    ...(maximumOnesLabel ? { maximumOnesLabel } : {}),
    ...(rule?.onesAs ? { onesAs: rule.onesAs } : {}),
    ...(pools.some(p => p.onesBonus) ? { onesBonus: Math.max(...pools.map(p => p.onesBonus ?? 0)) } : {}),
    ...(pools.some(p => p.explode) ? { explode: pools.some(p => p.explode === 'repeat') ? 'repeat' as const : 'once' as const } : {}),
    ...(rule?.label ? { label: rule.label } : {}) };
}

/** Host-applied damage dice rules of the weapon's damage pool, sent with the damage roll. */
export function weaponDamageRules(_c: CharacterSheet, weapon: Weapon, extra: readonly ExtraDamagePool[] = []): { onesAs?: number; onesBonus?: number; explode?: 'once' | 'repeat'; label?: string } | undefined {
  const pool = damagePool(weapon, extra);
  if (!pool?.onesAs && !pool?.explode && !pool?.onesBonus) return undefined;
  return { ...(pool.onesAs ? { onesAs: pool.onesAs } : {}), ...(pool.onesBonus ? { onesBonus: pool.onesBonus } : {}),
    ...(pool.explode ? { explode: pool.explode } : {}),
    label: (pool.label ?? weapon.feature?.name ?? weapon.name).slice(0, 60) };
}

/** Extra damage of a critical hit: the maximum result of the (kept) damage dice, never the modifiers. */
export function criticalBonus(expression: string): number {
  let sum = 0;
  for (const m of expression.matchAll(/(?:^|\+)(\d+)d(\d+)(?:kh(\d+))?/gi)) sum += Number(m[3] ?? m[1]) * Number(m[2]);
  return sum;
}

/** True when a spell's text asks the player to make a Spellcast Roll (not merely mentions one). */
export function asksSpellcastRoll(text: string): boolean {
  return /\b(make|makes|made|roll|rolls|cast)\b[^.]{0,40}spellcast roll/i.test(text);
}

export function isTrait(name: string): name is TraitName {
  return TRAIT_SET.has(name);
}

export interface RollContext {
  damageSource?: string;
  dice?: number[];
  deathrun?: { effectId: string; count: number };
  resourceOnes?: string[];
  /** Comma separated roll targets of the original roll, for example `attack,trait:Agility,action`. */
  source: string;
  hope: number;
  fear: number;
  total: number;
  outcome?: 'hope' | 'fear';
  weapon?: string;
  kind?: 'duality' | 'damage';
  difficulty?: number;
}
