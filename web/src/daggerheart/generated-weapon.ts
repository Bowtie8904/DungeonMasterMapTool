import type { Step, Trait } from '../automation-v2/schema';
import { readAutomationState, sourceInstances } from './automation-state';
import { isSourceWeapon, SOURCE_WEAPON, TRAIT_ORDER, type CharacterSheet, type TraitName, type Weapon } from './data';
import { addEffect, automationSources, traitTotal } from './engine';

type GeneratedWeaponStep = Extract<Step, { type: 'generatedWeapon' }>;

/**
 * Where a source-granted weapon comes from (task F4): a v1 `unarmedWeapon` template or a v2 `generatedWeapon` step. The first
 * active source in sheet order that declares one grants it, as v1 did.
 */
export type GeneratedWeaponSpec =
  | { kind: 'v1'; weapon: Omit<Weapon, 'trait'> }
  | { kind: 'v2'; automation: object; step: GeneratedWeaponStep };

/** The v1 effect that gave the v1 weapon its +1 Evasion; a v2 source declares its own modifiers on the step instead. */
const V1_EFFECT_SOURCE = 'Brawler unarmed weapon';

/** A v2 source's generated weapon: a top-level step of an unconditional passive rule (the only place validation allows it). */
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
    if (automation.unarmedWeapon) return { kind: 'v1', weapon: automation.unarmedWeapon };
    const step = v2Step(automation);
    if (step) return { kind: 'v2', automation, step };
  }
  return undefined;
}

/** The trait with the highest total; the first in trait order wins a tie. */
function highestTrait(c: CharacterSheet, names: readonly TraitName[] = TRAIT_ORDER): TraitName {
  return names.reduce((best, name) => traitTotal(c, name) > traitTotal(c, best) ? name : best);
}

/** The saved value of a v2 source's trait-choice state, when it holds one of the allowed traits. */
function savedTrait(c: CharacterSheet, automation: object, state: string): TraitName | undefined {
  const key = sourceInstances(c).find(instance => instance.automation === automation)?.key;
  const value = key === undefined ? undefined : readAutomationState(c)?.sources[key]?.state?.[state];
  return typeof value === 'string' && (TRAIT_ORDER as readonly string[]).includes(value) ? value as TraitName : undefined;
}

/**
 * The trait of a v2 generated weapon: its fixed trait, else the source state's saved choice, else the trait the weapon was
 * generated with before (kept while the player has not chosen, as v1 kept its first default), else the highest trait.
 */
function v2Trait(c: CharacterSheet, spec: Extract<GeneratedWeaponSpec, { kind: 'v2' }>, previous?: TraitName): TraitName {
  const trait = spec.step.trait;
  if (typeof trait === 'string') return trait as Trait;
  return savedTrait(c, spec.automation, trait.state) ?? previous ?? highestTrait(c);
}

/**
 * Keeps the source-granted weapon in sync (task F4; formerly `syncBrawler`): while a source grants one and the character has no
 * other active weapon, it is the only active weapon; otherwise it is removed. A v1 template also keeps v1's +1 Evasion effect.
 */
export function syncGeneratedWeapon(c: CharacterSheet): void {
  const spec = generatedWeaponSpec(c);
  c.carriedWeapons = c.carriedWeapons.filter(w => !w.generated);
  const real = c.activeWeapons.filter(w => !w.generated);
  if (spec?.kind !== 'v1' || real.length) c.effects = c.effects.filter(e => e.source !== V1_EFFECT_SOURCE);
  if (!spec || real.length) {
    c.activeWeapons = real;
    return;
  }
  const previous = c.activeWeapons.find(isSourceWeapon);
  const instanceId = previous?.instanceId;
  if (spec.kind === 'v1') {
    const trait = c.brawlerTrait ?? c.activeWeapons.find(w => w.generated)?.trait ?? highestTrait(c);
    c.brawlerTrait = trait;
    c.activeWeapons = [{ ...structuredClone(spec.weapon), trait, generated: SOURCE_WEAPON, ...(instanceId ? { instanceId } : {}) }];
    if (!c.effects.some(e => e.source === V1_EFFECT_SOURCE)) addEffect(c, {
      name: 'I Am The Weapon', kind: 'buff', text: '+1 Evasion while Brawler\'s Strike is your only active weapon.',
      modifiers: [{ stat: 'evasion', value: 1 }],
    }, V1_EFFECT_SOURCE);
    return;
  }
  const { name, slot, range, damage, damageType, hands, tier } = spec.step;
  c.activeWeapons = [{ name, slot, range, damage, damageType, hands, tier, trait: v2Trait(c, spec, previous?.trait),
    generated: SOURCE_WEAPON, ...(instanceId ? { instanceId } : {}) }];
}

/**
 * How the player chooses the trait of a source-granted weapon: the v1 sheet field, or the declared state of a v2 source (written
 * through the v2 commit path). Undefined when the trait is fixed or no source grants the weapon.
 */
export function generatedWeaponTraitChoice(c: CharacterSheet):
  | { kind: 'v1' }
  | { kind: 'v2'; automation: object; state: string }
  | undefined {
  const spec = generatedWeaponSpec(c);
  if (!spec) return undefined;
  if (spec.kind === 'v1') return { kind: 'v1' };
  return typeof spec.step.trait === 'object' ? { kind: 'v2', automation: spec.automation, state: spec.step.trait.state } : undefined;
}

/** The name of the generated weapon an automation block (v1 or v2) grants, if any. */
export function grantedWeaponName(automation: unknown): string | undefined {
  const v1 = (automation as { unarmedWeapon?: { name?: unknown } } | undefined)?.unarmedWeapon;
  if (v1 && typeof v1.name === 'string') return v1.name;
  return v2Step(automation)?.name;
}

/** Whether an automation block (v1 or v2) grants a generated weapon of this name; the weapon row shows that source's text. */
export function grantsWeapon(automation: unknown, name: string): boolean {
  return grantedWeaponName(automation) === name;
}
