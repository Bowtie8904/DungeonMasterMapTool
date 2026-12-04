// Task J1: transformation forms (v1 Wildshape: `Automation.beastforms`, `ActionDef.beastform`/`evolution`/`assumeBeastform`,
// `beastformFree`; druid.ts `buildBeastform`). A source declares the forms of a form family (`form` steps); a `transform` step
// composes the chosen form into one effect: the form's attack as the effect's replacement weapon, its trait and Evasion bonuses as
// passive modifiers, its advantages and features as features the effect grants, and the transformation marker. Nothing here is
// keyed to a family or feature name: the family, the label and every number come from the declarations and the step.
import { TRAITS, type Automation, type Duration, type Effect, type EffectEnd, type EffectFeature, type FormStep, type Rule,
  type Step, type Trait } from './schema';
import { fillEffectTexts } from './required-texts';

/** The form family v1 Beastform data converts into, and the label v1 names its effects, page and messages with. */
export const V1_FORM_GROUP = 'beastform';
export const V1_FORM_LABEL = 'Beastform';

/** The player's choice of a form (v1 `BeastformChoice`): the form, and for evolved and hybrid forms their parts. */
export interface TransformChoice {
  form: string;
  /** An evolved form: the ordinary form it builds on. */
  base?: string;
  /** A hybrid form: the ordinary forms it combines, and the advantages and feature names chosen from them. */
  categories?: string[];
  advantages?: string[];
  features?: string[];
  /** With evolution: the trait raised by 1. */
  trait?: Trait;
}

/**
 * The `transform` interaction (v1's Beastform dialog): `forms` are every form of the family the step offers (the dialog lists those
 * of at most `tier`, and offers the others as parts of evolved and hybrid forms); `evolution` also asks for a trait.
 */
export interface TransformRequest {
  prompt: string;
  label: string;
  evolution: boolean;
  tier: number;
  forms: FormStep[];
}

/** A form's advantages and features, deduplicated across the parts of a hybrid (v1 `beastformParts`). */
export function formParts(catalog: readonly FormStep[], categories: readonly string[]): { advantages: string[]; features: EffectFeature[] } {
  const forms = catalog.filter(form => categories.includes(form.name));
  return {
    advantages: [...new Set(forms.flatMap(form => form.advantages ?? []))],
    features: [...new Map(forms.flatMap(form => form.features ?? []).map(feature => [feature.name, feature])).values()],
  };
}

const DIE_SIZES = [4, 6, 8, 10, 12, 20];

/** Steps of an action rule, nested ones included, that apply an effect to the rule's own character. */
function ownEffectSteps(steps: readonly Step[], visit: (step: Extract<Step, { type: 'applyEffect' }>) => void): void {
  for (const step of steps) {
    if (step.type === 'applyEffect' && step.target === undefined) visit(step);
    if (step.type === 'branch') { ownEffectSteps(step.then, visit); ownEffectSteps(step.else ?? [], visit); }
    else if (step.type === 'forEach') ownEffectSteps(step.steps, visit);
    else if (step.type === 'table') step.outcomes.forEach(outcome => ownEffectSteps(outcome.steps ?? [], visit));
  }
}

const isDamageRulesRule = (rule: Rule) => rule.trigger.type === 'passive' && rule.condition === undefined
  && rule.steps.length > 0 && rule.steps.every(step => step.type === 'damageRules');

/**
 * The features a form effect grants, as nested sources: v1 links what a feature's sheet action applies to the form (the applied
 * effect requires the form effect, engine.ts `runActionDetailed`), so each such effect lasts only while the form effect `formKey`
 * is held. A form feature's `ends` belong to the form effect, not to the feature.
 */
export function linkFormFeatures(features: readonly EffectFeature[], formKey: string): EffectFeature[] {
  return features.map(feature => {
    const { name, text } = feature;
    if (!feature.automation) return { name, text };
    const automation = structuredClone(feature.automation) as Automation;
    for (const rule of automation.rules) {
      if (rule.trigger.type !== 'action') continue;
      ownEffectSteps(rule.steps, step => {
        const linked = `hasEffect(${JSON.stringify(formKey)})`;
        const own = step.effect.while;
        step.effect.while = own === undefined ? { expr: linked }
          : { expr: `(${typeof own === 'boolean' ? String(own) : own.expr}) && ${linked}` };
      });
    }
    return { name, text, automation };
  });
}

/** The form effect takes the damage rules of its first feature that has any (druid.ts copies only that feature's `damage`). */
function firstDamageRules(features: readonly EffectFeature[]): EffectFeature[] {
  let found = false;
  return features.map(feature => {
    if (!feature.automation?.rules.some(isDamageRulesRule)) return feature;
    if (!found) { found = true; return feature; }
    return { ...feature, automation: { ...feature.automation, rules: feature.automation.rules.filter(rule => !isDamageRulesRule(rule)) } };
  });
}

export interface ComposeOptions {
  group: string;
  label: string;
  /** The character's tier: the form must be of at most this tier unless `anyTier` (a fixed form, v1 `assumeBeastform`). */
  tier: number;
  anyTier?: boolean;
  evolution?: boolean;
  duration?: Duration;
}

/**
 * The form effect of `choice` (v1 `buildBeastform`, with v1's messages, the label in place of "Beastform"), and the Stress its form
 * adds (a hybrid's). Throws an Error with the message the player sees for a choice that is not allowed.
 */
export function composeForm(catalog: readonly FormStep[], choice: TransformChoice, options: ComposeOptions): {
  effect: Effect; stress: number; form: FormStep; base: FormStep } {
  const { label } = options;
  const form = catalog.find(item => item.name === choice.form && (options.anyTier || item.tier <= options.tier));
  if (!form) throw new Error(`Choose a ${label} of your tier or lower.`);
  if (options.evolution && !(TRAITS as readonly string[]).includes(choice.trait ?? ''))
    throw new Error('Choose the trait raised by Evolution.');
  let base = form;
  if (form.evolved) {
    const selected = catalog.find(item => item.name === choice.base && item.tier <= form.evolved!.maxTier && !item.evolved && !item.hybrid);
    if (!selected) throw new Error(`Choose an ordinary category of tier ${form.evolved.maxTier} or lower.`);
    base = selected;
  }
  let advantages = base.advantages ?? [];
  let features = base.features ?? [];
  if (form.hybrid) {
    const hybrid = form.hybrid;
    const categories = choice.categories ?? [];
    if (categories.length !== hybrid.count || new Set(categories).size !== hybrid.count
      || categories.some(name => !catalog.some(item => item.name === name && item.tier <= hybrid.maxTier && !item.evolved && !item.hybrid)))
      throw new Error(`Choose ${hybrid.count} different ordinary categories of tier ${hybrid.maxTier} or lower.`);
    const parts = formParts(catalog, categories);
    advantages = choice.advantages ?? [];
    const names = choice.features ?? [];
    if (advantages.length !== hybrid.advantages || new Set(advantages).size !== hybrid.advantages
      || advantages.some(advantage => !parts.advantages.includes(advantage)))
      throw new Error(`Choose ${hybrid.advantages} different advantages from the selected categories.`);
    if (names.length !== hybrid.features || new Set(names).size !== hybrid.features
      || names.some(name => !parts.features.some(feature => feature.name === name)))
      throw new Error(`Choose ${hybrid.features} different features from the selected categories.`);
    features = parts.features.filter(feature => names.includes(feature.name));
  }
  if (!base.trait || !base.damage) throw new Error(`The selected ${label} has no attack statistics.`);
  let damage = base.damage;
  if (form.evolved?.increaseDie)
    damage = damage.replace(/d(\d+)/, (_, sides: string) => `d${DIE_SIZES[Math.min(DIE_SIZES.length - 1, DIE_SIZES.indexOf(Number(sides)) + 1)]}`);
  const damageBonus = form.evolved?.damage ?? 0;
  const name = `${label}: ${form.name}${form.evolved ? ` (${base.name})` : ''}`;
  const list = advantages.join(', ');
  const rules: Rule[] = [
    { id: 'modifiers-0', trigger: { type: 'passive' },
      steps: [{ type: 'modify', stat: `trait.${base.trait}`, value: (base.bonus ?? 0) + (form.evolved?.trait ?? 0) }] },
    { id: 'modifiers-1', trigger: { type: 'passive' },
      steps: [{ type: 'modify', stat: 'evasion', value: (base.evasion ?? 0) + (form.evolved?.evasion ?? 0) }] },
  ];
  if (damageBonus) rules.push({ id: `modifiers-${rules.length}`,
    trigger: { type: 'roll', phase: 'before', on: 'damage', activation: 'automatic', scope: 'any' },
    steps: [{ type: 'rollModifier', value: damageBonus }] });
  if (options.evolution) rules.push({ id: `modifiers-${rules.length}`, trigger: { type: 'passive' },
    steps: [{ type: 'modify', stat: `trait.${choice.trait!}`, value: 1 }] });
  const advantageFeature: EffectFeature = {
    name: `${label} Advantages`, text: `Gain advantage on: ${list}.`,
    automation: { rules: [{
      id: 'option-advantages', label: `${form.name}: ${list}`,
      trigger: { type: 'roll', phase: 'before', on: 'duality', activation: 'optional', audience: 'self', scope: 'any' },
      steps: [{ type: 'rollModifier', value: 0 }, { type: 'dualityDice', operation: 'advantage' }],
      description: `Only a roll related to ${list}.`,
      presentation: { mergeRollModifier: true, optionId: 'advantages' },
    }] },
  };
  const ends: EffectEnd[] = features.flatMap(feature => 'ends' in feature && Array.isArray(feature.ends) ? structuredClone(feature.ends) : []);
  const effect: Effect = {
    key: name, name, kind: 'buff', duration: options.duration ?? 'manual', stacking: 'replaceKey', group: options.group,
    text: `${form.name}${form.evolved ? ` - ${base.name}` : ''}. Gain advantage on: ${list}.`,
    ...ends.length && { ends },
    automation: { rules },
    weapon: { name, trait: base.trait, damage, damageType: 'phys', range: base.range ?? 'Melee', slot: 'Primary', hands: 2, tier: form.tier },
    features: [advantageFeature, ...linkFormFeatures(firstDamageRules(features), name)],
    transformation: { label },
  };
  // Task TX3a: the required texts of its rules, named by the form and its Advantages feature as they were shown.
  fillEffectTexts(effect);
  return { effect, stress: form.hybrid?.stress ?? 0, form, base };
}

/** The report line of a transformation (v1 `transformBeastform` and `assumeBeastform`). */
export function transformedLine(effect: Effect, label: string, options: { fixed?: string; duration?: Duration; trait?: Trait }): string {
  if (options.fixed !== undefined) return `Transformed into ${options.fixed}${options.duration === 'scene' ? ' for the scene' : ''}.`;
  return `Transformed into ${effect.name.slice(`${label}: `.length)}${options.trait ? `; Evolution: +1 ${options.trait}` : ''}.`;
}
