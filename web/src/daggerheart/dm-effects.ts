// DM-managed effects on the sheet (`dm-custom-effect`): the use count and modifier badges the effects page shows for a DM
// effect, read from the instance's own automation (docs/AUTOMATION_V2_SCHEMA.md, "DM custom effects"). The host creates,
// protects, expires and spends them; the sheet only displays them.

import { signed } from '../core/util/format';
import { isAutomation, type Automation, type Step } from '../automation-v2/schema';
import { readAutomationState } from './automation-state';
import { type CharacterSheet } from './data';
import { signedDice, type ActiveEffect } from './engine';

export interface DmEffectUses {
  remaining: number;
  max: number;
  /** "Expires after <roll> rolls" when a matching roll spends the uses instead of the effect's options and actions. */
  expires?: string;
}

/** The number state of a DM effect's remaining uses (written by the host's `DmCustomEffects`). */
export const DM_USES_STATE = 'dmUses';
/** The after-roll rule that spends a DM effect's use on a matching roll; its description is the "Expires after" line. */
export const DM_USE_ON_ROLL_RULE = 'dm-use-on-roll';

const v2Automation = (e: ActiveEffect): Automation | undefined => {
  const automation = (e as { automation?: unknown }).automation;
  return isAutomation(automation) ? automation : undefined;
};

/** The use limit of a DM-managed effect, or undefined when it has none (or is not DM-managed). */
export function dmEffectUses(c: CharacterSheet, e: ActiveEffect): DmEffectUses | undefined {
  if (!e.dmManaged) return undefined;
  const automation = v2Automation(e);
  if (!automation) return undefined;
  const declaration = automation.rules.flatMap(rule => rule.trigger.type === 'passive' ? rule.steps : [])
    .find((step): step is Extract<Step, { type: 'state' }> => step.type === 'state' && step.id === DM_USES_STATE);
  if (!declaration) return undefined;
  const saved = readAutomationState(c)?.sources[`effect:${e.id}`]?.state?.[DM_USES_STATE];
  const initial = typeof declaration.initial === 'number' ? declaration.initial : 0;
  const remaining = typeof saved === 'number' ? saved : initial;
  const max = typeof declaration.max === 'number' ? declaration.max : initial;
  const expires = automation.rules.find(rule => rule.id === DM_USE_ON_ROLL_RULE)?.description;
  return { remaining, max, ...expires && { expires } };
}

/**
 * The modifier badges of a DM-managed effect (`evasion +1`, `next attack roll +1+1d4`): its unconditional passive
 * `modify`/`grant` steps and automatic before-roll `rollModifier` rules.
 */
export function dmEffectModifierTags(e: ActiveEffect): string[] {
  const automation = e.dmManaged ? v2Automation(e) : undefined;
  if (!automation) return [];
  const amount = (value: unknown, dice?: { count: unknown; sides: unknown; subtract?: true }) => {
    const n = typeof value === 'number' ? value : 0;
    // A penalty die reads `-1d6`.
    if (dice && typeof dice.count === 'number' && typeof dice.sides === 'number')
      return `${n ? signed(n) : ''}${signedDice(`${dice.subtract ? '-' : ''}${dice.count}d${dice.sides}`)}`;
    return signed(n);
  };
  const tags: string[] = [];
  for (const rule of automation.rules) {
    if (rule.condition !== undefined) continue;
    const trigger = rule.trigger;
    for (const step of rule.steps) {
      if (trigger.type === 'passive' && step.type === 'modify')
        tags.push(`${step.stat.replace('trait.', '')} ${amount(step.value)}`);
      else if (trigger.type === 'passive' && step.type === 'grant' && step.lifetime === 'source')
        tags.push(`${step.stat === 'hp' ? 'hpSlots' : step.stat === 'stress' ? 'stressSlots' : step.stat} ${amount(step.amount)}`);
      else if (trigger.type === 'roll' && trigger.phase === 'before' && trigger.activation === 'automatic' && step.type === 'rollModifier')
        tags.push(`next ${trigger.on.replace(/^(?:source|trait):/, '')} roll ${amount(step.value, step.dice)}`);
    }
  }
  return tags;
}
