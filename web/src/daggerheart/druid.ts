import { CharacterSheet, Feature, TraitName, TRAIT_ORDER, Weapon, tierOf } from './data';
import type { CompendiumFile } from './compendium';
import {
  ActionDef, Automation, BeastformDef, EffectDef, activeFeatures, addEffect, isTransformationEffect, runActionDetailed, transformationLabel,
  syncEffectDependencies,
} from './engine';
import { convertV1Automation } from '../automation-v2/convert-v1';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import { formSteps } from '../automation-v2/runtime';
import type { Automation as V2Automation, FormStep } from '../automation-v2/schema';
import { V1_FORM_GROUP } from '../automation-v2/transform';

const isV2 = (automation: unknown): automation is V2Automation =>
  typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');

export interface BeastformChoice {
  form: string;
  base?: string;
  categories?: string[];
  advantages?: string[];
  features?: string[];
  trait?: TraitName;
}

export function beastformCatalog(c: CharacterSheet): BeastformDef[] {
  return c.features.flatMap(f => f.automation?.beastforms ?? []);
}

export function beastformParts(catalog: BeastformDef[], categories: string[]): { advantages: string[]; features: NonNullable<BeastformDef['features']> } {
  const forms = catalog.filter(f => categories.includes(f.name));
  return {
    advantages: [...new Set(forms.flatMap(f => f.advantages ?? []))],
    features: [...new Map(forms.flatMap(f => f.features ?? []).map(f => [f.name, f])).values()],
  };
}

export function buildBeastform(c: CharacterSheet, choice: BeastformChoice, evolution: boolean,
  catalog: BeastformDef[] = beastformCatalog(c), anyTier = false): { effect: EffectDef; stress: number } {
  const form = catalog.find(f => f.name === choice.form && (anyTier || f.tier <= tierOf(c.level)));
  if (!form) throw new Error('Choose a Beastform of your tier or lower.');
  if (evolution && !TRAIT_ORDER.includes(choice.trait!)) throw new Error('Choose the trait raised by Evolution.');
  let base = form;
  if (form.evolved) {
    const selected = catalog.find(f => f.name === choice.base && f.tier <= form.evolved!.maxTier && !f.evolved && !f.hybrid);
    if (!selected) throw new Error(`Choose an ordinary category of tier ${form.evolved.maxTier} or lower.`);
    base = selected;
  }
  let advantages = base.advantages ?? [];
  let features = base.features ?? [];
  if (form.hybrid) {
    const h = form.hybrid;
    const categories = choice.categories ?? [];
    if (categories.length !== h.count || new Set(categories).size !== h.count
      || categories.some(name => !catalog.some(f => f.name === name && f.tier <= h.maxTier && !f.evolved && !f.hybrid))) {
      throw new Error(`Choose ${h.count} different ordinary categories of tier ${h.maxTier} or lower.`);
    }
    const parts = beastformParts(catalog, categories);
    advantages = choice.advantages ?? [];
    const names = choice.features ?? [];
    if (advantages.length !== h.advantages || new Set(advantages).size !== h.advantages || advantages.some(a => !parts.advantages.includes(a))) {
      throw new Error(`Choose ${h.advantages} different advantages from the selected categories.`);
    }
    if (names.length !== h.features || new Set(names).size !== h.features || names.some(n => !parts.features.some(f => f.name === n))) {
      throw new Error(`Choose ${h.features} different features from the selected categories.`);
    }
    features = parts.features.filter(f => names.includes(f.name));
  }
  if (!base.trait || !base.damage) throw new Error('The selected Beastform has no attack statistics.');
  let damage = base.damage;
  if (form.evolved?.increaseDie) damage = damage.replace(/d(\d+)/, (_, sides: string) => {
    const sizes = [4, 6, 8, 10, 12, 20];
    return `d${sizes[Math.min(sizes.length - 1, sizes.indexOf(Number(sides)) + 1)]}`;
  });
  const damageBonus = form.evolved?.damage ?? 0;
  const name = `Beastform: ${form.name}${form.evolved ? ` (${base.name})` : ''}`;
  const weapon: Weapon = {
    name, generated: 'beastform', trait: base.trait, damage, damageType: 'phys', range: base.range ?? 'Melee',
    slot: 'Primary', hands: 2, tier: form.tier,
  };
  const temporary: Feature[] = features.map(f => ({ ...structuredClone(f), source: name }));
  temporary.unshift({
    source: name, name: 'Beastform Advantages', text: `Gain advantage on: ${advantages.join(', ')}.`,
    automation: { rollOptions: [{
      id: 'advantages', label: `${form.name}: ${advantages.join(', ')}`, description: `Only a roll related to ${advantages.join(', ')}.`,
      roll: 'duality', advantage: 'advantage',
    }] },
  });
  const effect: EffectDef = {
    name, kind: 'buff', group: 'beastform', beastform: true, weapon, features: temporary,
    text: `${form.name}${form.evolved ? ` - ${base.name}` : ''}. Gain advantage on: ${advantages.join(', ')}.`,
    modifiers: [
      { stat: `trait.${base.trait}`, value: (base.bonus ?? 0) + (form.evolved?.trait ?? 0) },
      { stat: 'evasion', value: (base.evasion ?? 0) + (form.evolved?.evasion ?? 0) },
      ...(damageBonus ? [{ roll: 'damage', value: damageBonus }] : []),
      ...(evolution ? [{ stat: `trait.${choice.trait}`, value: 1 }] : []),
    ],
    ...(features.some(f => f.name === 'Fragile') ? { endOnDamage: 2 } : {}),
    ...(features.find(f => f.automation?.damage)?.automation?.damage ? { damage: structuredClone(features.find(f => f.automation?.damage)!.automation!.damage) } : {}),
  };
  return { effect, stress: form.hybrid?.stress ?? 0 };
}

/**
 * The inventory item that lets this Beastform category skip the Beastform Stress cost (Puddleduck's Fins): its v1 `beastformFree`,
 * or (task J1, a mixed sheet) its v2 `formWaiver` of the Beastform family.
 */
export function freeBeastformItem(c: CharacterSheet, form: string): string | undefined {
  return c.inventory.find(i => i.qty > 0 && (isV2(i.automation)
    ? formSteps(i.automation, 'formWaiver').some(step => step.group === V1_FORM_GROUP && step.forms.includes(form))
    : i.automation?.beastformFree?.includes(form)))?.name;
}

/**
 * Task J1: the forms of `group` the class catalog declares, for a v2 `transform` with `catalog` (v1 `catalogBeastforms`): the `form`
 * steps of v2 class features, and each v1 Beastform category converted on its own (a category whose features do not convert yet is
 * not offered).
 */
export function catalogFormSteps(classes: CompendiumFile, group: string): FormStep[] {
  return classes.entries.flatMap(e => (e.features ?? []).flatMap(f => {
    const automation = f.automation as unknown;
    if (isV2(automation)) return formSteps(automation, 'form').filter(step => step.group === group);
    if (group !== V1_FORM_GROUP) return [];
    return (f.automation?.beastforms ?? []).flatMap(form => structuredClone(convertedForm(form)));
  }));
}

/** v1 Beastform categories converted once per definition (the sheet asks for the catalog's forms whenever it checks an item's row). */
const convertedForms = new Map<string, FormStep[]>();
function convertedForm(form: BeastformDef): FormStep[] {
  const key = JSON.stringify(form);
  let converted = convertedForms.get(key);
  if (!converted) {
    try {
      converted = formSteps(convertV1Automation({ beastforms: [form] }, 'classes', '/automation'), 'form');
    } catch (error) {
      if (!(error instanceof CatalogValidationError)) throw error;
      // A category whose features use fields that do not convert yet cannot become a v2 form effect (its v1 features would run
      // nowhere): say which one, and why, instead of hiding it silently.
      const problem = error.diagnostics[0];
      console.warn(`The class catalog's ${form.name} Beastform is not offered to v2 transformations: ${problem?.path ?? ''} ${problem?.message ?? error.message}`.trim());
      converted = [];
    }
    if (convertedForms.size >= 256) convertedForms.clear();
    convertedForms.set(key, converted);
  }
  return converted;
}

export function transformBeastform(c: CharacterSheet, key: string, a: Automation, action: ActionDef, choice: BeastformChoice): string[] {
  const result = buildBeastform(c, choice, !!action.evolution);
  const free = action.evolution ? undefined : freeBeastformItem(c, choice.form);
  const costAction = { ...action, cost: { ...action.cost, stress: (free ? 0 : Number(action.cost?.stress ?? 0)) + result.stress } };
  const log = runActionDetailed(c, key, a, costAction, action.label);
  if (!log) throw new Error('Cannot pay the transformation cost.');
  addEffect(c, result.effect, action.label);
  syncEffectDependencies(c);
  return [...log, ...(free ? [`${free}: no Stress marked for this Beastform.`] : []),
    `Transformed into ${result.effect.name.slice('Beastform: '.length)}${action.evolution ? `; Evolution: +1 ${choice.trait}` : ''}.`];
}

/**
 * Druid class Beastform categories from the class catalog, for items that transform any character (Yeti Coat). Task J1: a v2 class
 * catalog declares them as `form` steps, which keep their v2 feature automation.
 */
export function catalogBeastforms(classes: CompendiumFile): BeastformDef[] {
  return classes.entries.flatMap(e => (e.features ?? []).flatMap(f => isV2(f.automation)
    ? formSteps(f.automation as unknown as V2Automation, 'form').filter(step => step.group === V1_FORM_GROUP)
      .map(({ type: _type, group: _group, ...form }) => form as unknown as BeastformDef)
    : f.automation?.beastforms ?? []));
}

export function assumeBeastform(c: CharacterSheet, key: string, a: Automation, action: ActionDef, catalog: BeastformDef[]): string[] {
  const spec = action.assumeBeastform;
  if (!spec) throw new Error('This action has no Beastform.');
  const form = catalog.find(f => f.name === spec.form);
  if (!form || form.evolved || form.hybrid) throw new Error(`The class catalog has no ${spec.form} Beastform.`);
  const result = buildBeastform(c, { form: spec.form }, false, catalog, true);
  const log = runActionDetailed(c, key, a, action, action.label);
  if (!log) throw new Error('Cannot pay the transformation cost.');
  addEffect(c, { ...result.effect, ...(spec.until ? { until: spec.until } : {}) }, action.label);
  syncEffectDependencies(c);
  return [...log, `Transformed into ${spec.form}${spec.until === 'scene' ? ' for the scene' : ''}.`];
}

export function channelElement(c: CharacterSheet, key: string, a: Automation, action: ActionDef): string[] {
  const log = runActionDetailed(c, key, a, action, action.label);
  if (!log) throw new Error('Cannot channel this element.');
  const channel = c.effects.find(e => e.group === 'channel');
  if (!channel) throw new Error('Channeling configuration is missing its effect.');
  for (const f of activeFeatures(c)) {
    const benefit = f.automation?.channelBenefit;
    if (benefit && benefit.element === action.channel) addEffect(c, { ...structuredClone(benefit.effect), requiresEffect: channel.name }, f.name);
  }
  return log;
}

export function activateAura(c: CharacterSheet, key: string, a: Automation, action: ActionDef): string[] {
  const channel = c.effects.find(e => e.group === 'channel');
  const element = channel?.name.replace('Channeling: ', '');
  const feature = activeFeatures(c).find(f => f.name === `Elemental Aura: ${element}`);
  const effect = feature?.automation?.channelBenefit?.effect;
  if (!channel || !effect) throw new Error('Channel an element before activating its aura.');
  const log = runActionDetailed(c, key, a, action, action.label);
  if (!log) throw new Error('Elemental Aura is unavailable until your next rest.');
  addEffect(c, { ...structuredClone(effect), requiresEffect: channel.name, group: 'aura' }, 'Elemental Aura');
  return [...log, `Gained ${effect.name}.`];
}

/** False while the character holds a transformation form (a v1 Beastform or, task J1, a v2 `transformation`). */
export function canCastDomain(c: CharacterSheet): boolean {
  return !c.effects.some(isTransformationEffect);
}

/** The blocker of a domain spell while transformed: "Cannot cast domain spells in <label>" (v1: "in Beastform"). */
export function domainCastBlocker(c: CharacterSheet): string | null {
  return canCastDomain(c) ? null : `Cannot cast domain spells in ${transformationLabel(c)}`;
}
