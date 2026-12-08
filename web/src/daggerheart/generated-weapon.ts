import type { Step, Trait } from '../automation/schema';
import { signed } from '../core/util/format';
import { readAutomationState, sourceInstances } from './automation-state';
import { isSourceWeapon, isUnarmedWeapon, SOURCE_WEAPON, TRAIT_ORDER, UNARMED_TRAITS, UNARMED_WEAPON, type CharacterSheet, type TraitName,
  type UnarmedTrait, type Weapon } from './data';
import { automationSources, highestTrait, traitTotal, type ActiveEffect } from './engine';
import { sharedText } from './text-catalog';

type GeneratedWeaponStep = Extract<Step, { type: 'generatedWeapon' }>;

/**
 * Where a source-granted weapon comes from: a `generatedWeapon` step. The first active source in sheet order that
 * declares one grants it.
 */
export type GeneratedWeaponSpec = { kind: 'v2'; automation: object; step: GeneratedWeaponStep };

/** The source of a legacy stored effect giving the unarmed weapon +1 Evasion: a stored one is removed (the step carries its modifiers). */
export const V1_EFFECT_SOURCE = 'Brawler unarmed weapon';

/**
 * The ID and key of the buff that shows a generated weapon's own modifiers while it is the only active weapon. It is
 * display only (no modifiers, no automation): the stats come from the step itself, on the browser and the host fold alike.
 */
export const GENERATED_WEAPON_EFFECT = 'generated-weapon';

const STAT_LABELS: Record<string, string> = {
  evasion: 'Evasion', armorScore: 'Armor Score', armor: 'Armor Score', proficiency: 'Proficiency', majorThreshold: 'Major threshold',
  severeThreshold: 'Severe threshold', thresholds: 'damage thresholds', spellcast: 'Spellcast', loadoutMax: 'loadout size',
  hp: 'Hit Point slots', stress: 'Stress slots',
};
const statLabel = (stat: string) => STAT_LABELS[stat] ?? (stat.startsWith('trait.') ? stat.slice(6) : stat);

/** A source's generated weapon: a top-level step of an unconditional passive rule (the only place validation allows it). */
function v2Step(automation: unknown): GeneratedWeaponStep | undefined {
  const rules = (automation as { rules?: unknown } | undefined)?.rules;
  if (!Array.isArray(rules)) return undefined;
  for (const rule of rules as Array<{ trigger?: { type?: string }; condition?: unknown; steps?: unknown }>)
    if (rule?.trigger?.type === 'passive' && rule.condition === undefined && Array.isArray(rule.steps))
      for (const step of rule.steps as Step[]) if (step?.type === 'generatedWeapon') return step;
  return undefined;
}

export function generatedWeaponSpec(c: CharacterSheet): GeneratedWeaponSpec | undefined {
  for (const automation of automationSources(c)) {
    const step = v2Step(automation);
    if (step) return { kind: 'v2', automation, step };
  }
  return undefined;
}

/** The saved value of a source's trait-choice state, when it holds one of the allowed traits. */
function savedTrait(c: CharacterSheet, automation: object, state: string): TraitName | undefined {
  const key = sourceInstances(c).find(instance => instance.automation === automation)?.key;
  const value = key === undefined ? undefined : readAutomationState(c)?.sources[key]?.state?.[state];
  return typeof value === 'string' && (TRAIT_ORDER as readonly string[]).includes(value) ? value as TraitName : undefined;
}

/**
 * The trait of a generated weapon: its fixed trait, else the source state's saved choice, else the trait the weapon was
 * generated with before (kept while the player has not chosen), else the highest trait.
 */
function v2Trait(c: CharacterSheet, spec: GeneratedWeaponSpec, previous?: TraitName): TraitName {
  const trait = spec.step.trait;
  if (typeof trait === 'string') return trait as Trait;
  return savedTrait(c, spec.automation, trait.state) ?? previous ?? highestTrait(c);
}

/** The trait of the default unarmed attack: the saved choice, else the higher of Strength and Finesse (Strength on a tie). */
export function unarmedTrait(c: CharacterSheet): UnarmedTrait {
  if (c.unarmedTrait && (UNARMED_TRAITS as readonly string[]).includes(c.unarmedTrait)) return c.unarmedTrait;
  return traitTotal(c, 'Finesse') > traitTotal(c, 'Strength') ? 'Finesse' : 'Strength';
}

/**
 * The default unarmed attack (a punch or a kick): a two-handed Melee weapon dealing d4 physical damage with Proficiency,
 * using Strength or Finesse. Its name and feature are shared texts.
 */
function unarmedWeapon(c: CharacterSheet, instanceId: string | undefined): Weapon {
  return { generated: UNARMED_WEAPON, name: sharedText('sheet.equip.unarmedName'), slot: 'Primary', range: 'Melee', damage: 'd4',
    damageType: 'phys', hands: 2, tier: 1, trait: unarmedTrait(c),
    feature: { name: sharedText('sheet.equip.unarmedFeature'), text: sharedText('sheet.equip.unarmedText') },
    ...(instanceId ? { instanceId } : {}) };
}

/**
 * Keeps the generated weapon in sync: while a source grants one and the character has no other active weapon, it is the
 * only active weapon; without such a source the default unarmed attack takes its place; with a real active weapon neither
 * is present. A legacy stored +1 Evasion effect is removed.
 */
export function syncGeneratedWeapon(c: CharacterSheet): void {
  const spec = generatedWeaponSpec(c);
  c.carriedWeapons = c.carriedWeapons.filter(w => !w.generated);
  const real = c.activeWeapons.filter(w => !w.generated);
  c.effects = c.effects.filter(e => e.source !== V1_EFFECT_SOURCE);
  if (!spec || real.length) {
    c.activeWeapons = real.length ? real : [unarmedWeapon(c, c.activeWeapons.find(isUnarmedWeapon)?.instanceId)];
    syncGeneratedWeaponEffect(c, undefined);
    return;
  }
  const previous = c.activeWeapons.find(isSourceWeapon);
  const instanceId = previous?.instanceId;
  const { name, slot, range, damage, damageType, hands, tier } = spec.step;
  c.activeWeapons = [{ name, slot, range, damage, damageType, hands, tier, trait: v2Trait(c, spec, previous?.trait),
    generated: SOURCE_WEAPON, ...(instanceId ? { instanceId } : {}) }];
  syncGeneratedWeaponEffect(c, spec);
}

/**
 * The modifiers the generated weapon's buff lists (its own modify steps with a number value), as the effects page shows an
 * effect's modifiers. Display only: the stat folds read the step.
 */
export function generatedWeaponEffectModifiers(c: CharacterSheet, effect: Pick<ActiveEffect, 'id'>): Array<{ stat: string; value: number }> {
  if (effect.id !== GENERATED_WEAPON_EFFECT) return [];
  const spec = generatedWeaponSpec(c);
  return !spec ? [] : (spec.step.steps ?? [])
    .flatMap(item => item.type === 'modify' && typeof item.value === 'number' ? [{ stat: item.stat, value: item.value }] : []);
}

/** The name of the source that declares a generated weapon (its buff's name), else the weapon's name. */
function grantingSourceName(c: CharacterSheet, automation: object, fallback: string): string {
  const row = [...c.features, ...c.heritage, ...c.loadout].find(item => item.automation === automation);
  return row?.name ?? sourceInstances(c).find(instance => instance.automation === automation)?.name ?? fallback;
}

/**
 * Keeps the buff that shows a generated weapon's own modifiers: present while the weapon is the only active weapon and
 * declares own modify steps, named after the granting source, with a text listing them. It carries no modifiers, so neither stat fold counts it twice; an unchanged buff keeps its place in the list.
 */
function syncGeneratedWeaponEffect(c: CharacterSheet, spec: GeneratedWeaponSpec | undefined): void {
  const index = c.effects.findIndex(e => e.id === GENERATED_WEAPON_EFFECT);
  const modify = spec ? (spec.step.steps ?? []).filter(item => item.type === 'modify') : [];
  if (!spec || !modify.length) {
    if (index >= 0) c.effects.splice(index, 1);
    return;
  }
  const weapon = spec.step.name;
  const parts = modify.map(item => typeof item.value === 'number' ? `${signed(item.value)} ${statLabel(item.stat)}` : `${statLabel(item.stat)} modifier`);
  const numbers = modify.map(item => item.value).filter((value): value is number => typeof value === 'number');
  // An effect instance (key, stacking) without automation: the data migration and the host treat it as plain effect data.
  const effect = { id: GENERATED_WEAPON_EFFECT, key: GENERATED_WEAPON_EFFECT, name: grantingSourceName(c, spec.automation, weapon),
    kind: numbers.length === modify.length && numbers.every(value => value < 0) ? 'debuff' : 'buff', stacking: 'replaceKey',
    text: `${parts.join(', ')} while ${weapon} is your only active weapon.`, until: 'manual', source: weapon } as ActiveEffect;
  if (index < 0) c.effects.push(effect);
  else if (JSON.stringify(c.effects[index]) !== JSON.stringify(effect)) c.effects[index] = effect;
}

/**
 * How the player chooses the trait of a source-granted weapon: the declared state of an automation source (written through the
 * automation commit path). Undefined when the trait is fixed or no source grants the weapon.
 */
export function generatedWeaponTraitChoice(c: CharacterSheet): { kind: 'v2'; automation: object; state: string } | undefined {
  const spec = generatedWeaponSpec(c);
  if (!spec) return undefined;
  return typeof spec.step.trait === 'object' ? { kind: 'v2', automation: spec.automation, state: spec.step.trait.state } : undefined;
}

/** The name of the generated weapon an automation block grants, if any. */
export function grantedWeaponName(automation: unknown): string | undefined {
  return v2Step(automation)?.name;
}

/** Whether an automation block grants a generated weapon of this name; the weapon row shows that source's text. */
export function grantsWeapon(automation: unknown, name: string): boolean {
  return grantedWeaponName(automation) === name;
}
