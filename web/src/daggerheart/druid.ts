import { CharacterSheet, TraitName } from './data';
import type { CompendiumFile } from './compendium';
import { isTransformationEffect, transformationLabel } from './engine';
import { formSteps } from '../automation-v2/runtime';
import type { Automation as V2Automation, FormStep } from '../automation-v2/schema';

const isV2 = (automation: unknown): automation is V2Automation =>
  typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');

/** The player's choice of a transformation form (the form dialog's result, read by the v2 `transform` step). */
export interface BeastformChoice {
  form: string;
  base?: string;
  categories?: string[];
  advantages?: string[];
  features?: string[];
  trait?: TraitName;
}

/**
 * Task J1: the forms of `group` the class catalog declares, for a v2 `transform` with `catalog` (v1 `catalogBeastforms`): the `form`
 * steps of v2 class features. A v1 class feature runs nowhere (task M2) and declares no form (task M2c).
 */
export function catalogFormSteps(classes: CompendiumFile, group: string): FormStep[] {
  return classes.entries.flatMap(e => (e.features ?? []).flatMap(f => {
    const automation = f.automation as unknown;
    return isV2(automation) ? formSteps(automation, 'form').filter(step => step.group === group) : [];
  }));
}

/** False while the character holds a transformation form (task J1, a v2 `transformation`). */
export function canCastDomain(c: CharacterSheet): boolean {
  return !c.effects.some(isTransformationEffect);
}

/** The blocker of a domain spell while transformed: "Cannot cast domain spells in <label>" (v1: "in Beastform"). */
export function domainCastBlocker(c: CharacterSheet): string | null {
  return canCastDomain(c) ? null : `Cannot cast domain spells in ${transformationLabel(c)}`;
}
