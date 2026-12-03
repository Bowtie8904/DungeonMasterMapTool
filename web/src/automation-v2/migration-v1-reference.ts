// FROZEN REFERENCE for the one-time automation v2 data migration (`npm run automation:migrate-data`, data-migration.ts).
//
// The migration verifies every character by comparing what the sheet computes before (saved v1 data) and after (converted
// v2 data). The live browser no longer interprets v1 automation (task M2), so the "before" side needs the v1 evaluation the
// browser had when the migration was written: this module is a frozen copy of the derived-value fold of the retired v1
// engine (v1 `modifiers`/`conditionalModifiers`, v1 resource definitions, v1 martial stances) beside the v2 passive fold.
//
// It must NEVER be imported by live code: only data-migration.ts (and tests) may use it. `migration-v1-reference.test.ts`
// fails when any other module imports it. Do not extend it; it goes away with the migration command.

import { tierOf, type CharacterSheet, type TraitName } from '../daggerheart/data';
import { hpHealingFloor, syncDeathState } from '../daggerheart/death';
import { syncGeneratedWeapon } from '../daggerheart/generated-weapon';
import { syncCompanion } from '../daggerheart/companion';
import { activeCards, activeCardSources } from '../daggerheart/copycat';
import { migrateVitality } from '../daggerheart/vitality';
import {
  activeFeatures, activeWeapons, gmFearValue, loadoutDomainMatches, syncEffectDependencies,
  type ActiveEffect, type DerivedStats,
} from '../daggerheart/engine';
import { materializeSharedPools, passiveFoldSession, type PassiveFoldSession } from './dispatch';
import type { Automation as V2Automation } from './schema';

/** The v1 shapes this reference reads (frozen copies of the retired v1 engine types). */
type ModValue = number | string;
interface Modifier {
  stat?: string;
  value?: ModValue;
  traitValue?: TraitName;
  hopeMin?: number;
  requiresArmor?: boolean;
  armorFull?: boolean;
  requiresEffect?: string;
  loadoutDomain?: { domain: string; min: number };
  markedHpDivisor?: number;
  markedHpMultiplier?: number;
  markedStressMultiplier?: number;
  divisor?: number;
  round?: 'up' | 'down';
  min?: number;
  max?: number;
}
interface ResourceDef {
  id: string;
  label: string;
  initial?: ModValue;
  max?: ModValue;
  group?: string;
  groupMax?: ModValue;
  whileEffect?: string;
}
interface V1Automation {
  modifiers?: Modifier[];
  conditionalModifiers?: Modifier[];
  resources?: ResourceDef[];
  stances?: Array<{ name: string; tier: number }>;
  unarmoredBase?: { score: number; trait: TraitName; thresholdsByTier: Record<string, [number, number]> };
}
type V1Effect = ActiveEffect & { modifiers?: Modifier[]; resources?: ResourceDef[]; stance?: boolean };

const isV2Automation = (automation: unknown): automation is object =>
  typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');
const v1 = (automation: unknown): V1Automation | undefined => isV2Automation(automation) ? undefined : automation as V1Automation | undefined;
const effects = (c: CharacterSheet): V1Effect[] => c.effects as V1Effect[];

interface Scope { fold?: PassiveFoldSession }
const scopes = new WeakMap<CharacterSheet, Scope>();
function scoped<T>(c: CharacterSheet, fn: (scope: Scope) => T): T {
  const active = scopes.get(c);
  if (active) return fn(active);
  const scope: Scope = {};
  scopes.set(c, scope);
  try { return fn(scope); } finally { scopes.delete(c); }
}

function automationSources(c: CharacterSheet): unknown[] {
  return [c.activeArmor?.automation, ...activeWeapons(c).map(w => w.automation), ...activeFeatures(c).map(f => f.automation),
    ...c.heritage.map(f => f.automation), ...activeCards(c).map(d => d.automation),
    ...c.inventory.filter(i => i.qty > 0).map(i => i.automation)].filter(a => a !== undefined);
}

function resourceDefinitions(c: CharacterSheet): ResourceDef[] {
  const copied = activeCardSources(c).filter(source => source.key.startsWith('card:Copycat/')).map(source => source.auto);
  return [...new Map([...automationSources(c), ...copied, ...c.effects].flatMap(a => v1(a)?.resources ?? []).map(r => [r.id, r])).values()];
}

function evalValue(value: ModValue | undefined, c: CharacterSheet): number {
  if (typeof value === 'number') return value;
  if (!value) return 0;
  const m = /^([+-]?)@([\w-]+)$/.exec(value.trim());
  if (!m) return Number(value) || 0;
  const sign = m[1] === '-' ? -1 : 1;
  const key = m[2].toLowerCase();
  let n = 0;
  if (key === 'tier') n = tierOf(c.level);
  else if (key === 'fear') n = gmFearValue();
  else if (key === 'hope') n = c.hope.on;
  else if (key.startsWith('cards_')) n = [...c.loadout, ...c.vault].filter(d => d.domain.toLowerCase() === key.slice(6)).length;
  else if (key === 'level') n = c.level;
  else if (key === 'proficiency') n = c.proficiency.on;
  else if (key === 'armor_available') n = Math.max(0, c.armorTrack.slots - c.armorTrack.on);
  else if (key === 'armor_score') n = derivedStat(c, 'armorSlots');
  else if (key === 'spellcast') n = c.traits.find(t => t.spellcast)?.mod ?? 0;
  else if (key === 'total_spellcast') {
    const spellcast = c.traits.find(t => t.spellcast);
    n = spellcast ? referenceTraitTotal(c, spellcast.name) : 0;
  } else if (key === 'total_proficiency') n = derivedStat(c, 'proficiency');
  else if (key.startsWith('total_')) {
    const trait = c.traits.find(t => t.name.toLowerCase() === key.slice(6));
    n = trait ? referenceTraitTotal(c, trait.name) : 0;
  } else {
    const t = c.traits.find(x => x.name.toLowerCase() === key);
    n = t ? t.mod : c.resources?.[m[2]] ?? Object.entries(c.resources ?? {}).find(([id]) => id.toLowerCase() === key)?.[1] ?? 0;
  }
  return sign * n;
}

function modifierActive(c: CharacterSheet, modifier: Modifier): boolean {
  return (modifier.hopeMin === undefined || c.hope.on >= modifier.hopeMin)
    && (!modifier.requiresArmor || !!c.activeArmor)
    && loadoutDomainMatches(c, modifier.loadoutDomain)
    && (!modifier.armorFull || c.armorTrack.slots > 0 && c.armorTrack.on >= c.armorTrack.slots)
    && (!modifier.requiresEffect || c.effects.some(e => e.name === modifier.requiresEffect));
}

function modifierValue(m: Modifier, c: CharacterSheet): number {
  if (m.markedHpDivisor && m.markedHpDivisor > 0) return Math.floor(c.hp.on / m.markedHpDivisor);
  if (m.markedHpMultiplier !== undefined) return c.hp.on * m.markedHpMultiplier;
  if (m.markedStressMultiplier !== undefined) return c.stress.on * m.markedStressMultiplier;
  const value = m.traitValue ? referenceTraitTotal(c, m.traitValue) : evalValue(m.value, c);
  const scaled = m.divisor ? m.round === 'up' ? Math.ceil(value / m.divisor) : Math.floor(value / m.divisor) : value;
  return Math.min(m.max ?? Infinity, Math.max(m.min ?? -Infinity, scaled));
}

const V2_STATS: Readonly<Record<string, readonly string[]>> = { hpSlots: ['hp'], stressSlots: ['stress'], armorScore: ['armorScore', 'armor'] };

function namedSources(c: CharacterSheet): Array<{ auto?: unknown; mods?: Modifier[] }> {
  const effectAutomation = (e: ActiveEffect) => {
    const automation = (e as { automation?: unknown }).automation;
    return isV2Automation(automation) ? { auto: automation } : {};
  };
  return [
    ...(c.activeArmor ? [{ auto: c.activeArmor.automation }] : []),
    ...activeWeapons(c).map(w => ({ auto: w.automation })),
    ...activeFeatures(c).map(f => ({ auto: f.automation })),
    ...c.heritage.map(f => ({ auto: f.automation })),
    ...activeCards(c).map(d => ({ auto: d.automation })),
    ...c.inventory.filter(i => i.qty > 0).map(i => ({ auto: i.automation })),
    ...effects(c).map(e => ({ mods: e.modifiers ?? [], ...effectAutomation(e) })),
  ];
}

function statTotal(c: CharacterSheet, ...stats: string[]): number {
  return scoped(c, scope => {
    const sources = namedSources(c);
    const v2 = sources.flatMap(s => isV2Automation(s.auto) ? [s.auto as V2Automation] : []);
    const folded = v2.length ? (scope.fold ??= passiveFoldSession(c)).values(v2, stats.flatMap(stat => V2_STATS[stat] ?? [stat])) : undefined;
    return sources.reduce((total, s) => {
      const auto = v1(s.auto);
      const mods = s.mods ?? [...auto?.modifiers ?? [], ...auto?.conditionalModifiers ?? []];
      const value = mods.filter(m => modifierActive(c, m) && m.stat && stats.includes(m.stat)).reduce((n, m) => n + modifierValue(m, c), 0);
      const v2Value = isV2Automation(s.auto) ? folded?.get(s.auto as V2Automation)?.value ?? 0 : 0;
      return total + value + v2Value;
    }, 0);
  });
}

function cardUnarmoredBase(automation: unknown): V1Automation['unarmoredBase'] | undefined {
  if (!isV2Automation(automation)) return (automation as V1Automation | undefined)?.unarmoredBase;
  for (const rule of (automation as V2Automation).rules)
    if (rule.trigger.type === 'passive' && rule.condition === undefined)
      for (const step of rule.steps) if (step.type === 'unarmoredBase')
        return { score: step.score, trait: step.trait as TraitName, thresholdsByTier: step.thresholdsByTier as Record<string, [number, number]> };
  return undefined;
}

function unarmoredBase(c: CharacterSheet): { score: number; thresholds: [number, number] } | undefined {
  if (c.activeArmor) return undefined;
  const source = activeCards(c).find(card => cardUnarmoredBase(card.automation));
  const base = cardUnarmoredBase(source?.automation);
  const thresholds = base?.thresholdsByTier[String(tierOf(c.level))];
  return source && base && thresholds ? { score: base.score + referenceTraitTotal(c, base.trait), thresholds } : undefined;
}

function derivedStat(c: CharacterSheet, stat: keyof DerivedStats): number {
  return scoped(c, () => {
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
  });
}

/** The derived values as the v1-capable engine computed them (frozen reference). */
export function referenceDerivedStats(c: CharacterSheet): DerivedStats {
  return scoped(c, () => ({
    evasion: derivedStat(c, 'evasion'), armorSlots: derivedStat(c, 'armorSlots'), major: derivedStat(c, 'major'),
    severe: derivedStat(c, 'severe'), proficiency: derivedStat(c, 'proficiency'), loadoutMax: derivedStat(c, 'loadoutMax'),
  }));
}

/** A trait's total as the v1-capable engine computed it (frozen reference). */
export function referenceTraitTotal(c: CharacterSheet, name: TraitName): number {
  const base = c.traits.find(t => t.name === name)?.mod ?? 0;
  return base + statTotal(c, `trait.${name}`, 'traits');
}

function syncResources(c: CharacterSheet): void {
  c.resources ??= {};
  for (const r of resourceDefinitions(c)) {
    const max = r.max === undefined ? Infinity : Math.max(0, evalValue(r.max, c));
    const value = r.whileEffect && !c.effects.some(e => e.name === r.whileEffect) ? 0 : c.resources[r.id] ?? evalValue(r.initial, c);
    c.resources[r.id] = Math.max(0, Math.min(max, value));
  }
  const used = new Map<string, number>();
  for (const r of resourceDefinitions(c)) {
    if (!r.group || r.groupMax === undefined) continue;
    const before = used.get(r.group) ?? 0;
    c.resources[r.id] = Math.max(0, Math.min(c.resources[r.id], evalValue(r.groupMax, c) - before));
    used.set(r.group, before + c.resources[r.id]);
  }
  materializeSharedPools(c);
}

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

/** The sheet sync of the v1-capable engine (`syncDerived` before task M2), frozen for the migration's "before" observation. */
export function referenceSyncDerived(c: CharacterSheet): DerivedStats {
  migrateVitality(c);
  syncCompanion(c);
  syncEffectDependencies(c);
  syncDeathState(c);
  syncGeneratedWeapon(c);
  const stances = automationSources(c).flatMap(a => v1(a)?.stances ?? []);
  c.effects = effects(c).filter(e => !e.stance || c.hp.on < c.hp.slots
    && c.knownStances?.includes(e.name) && stances.some(s => s.name === e.name && s.tier <= tierOf(c.level)));
  syncResources(c);
  reconcileCapacity(c);
  const d = referenceDerivedStats(c);
  c.armorTrack.slots = Math.min(c.armorTrack.total, d.armorSlots);
  c.armorTrack.on = Math.min(c.armorTrack.on, c.armorTrack.slots);
  return d;
}
