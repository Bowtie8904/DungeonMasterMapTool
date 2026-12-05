import { CharacterSheet, TraitName } from './data';
import type { CompendiumFile } from './compendium';
import { isTransformationEffect, transformationLabel } from './engine';
import { sharedText } from './text-catalog';
import { formSteps } from '../automation/runtime';
import { isAutomation, type FormStep } from '../automation/schema';

/** The player's choice of a transformation form (the form dialog's result, read by the `transform` step). */
export interface BeastformChoice {
  form: string;
  base?: string;
  categories?: string[];
  advantages?: string[];
  features?: string[];
  trait?: TraitName;
}

/**
 * The forms of `group` the class catalog declares, for a `transform` with `catalog`: the `form`
 * steps of class features. Automation without rules declares no form.
 */
export function catalogFormSteps(classes: CompendiumFile, group: string): FormStep[] {
  return classes.entries.flatMap(e => (e.features ?? []).flatMap(f => {
    const automation = f.automation as unknown;
    return isAutomation(automation) ? formSteps(automation, 'form').filter(step => step.group === group) : [];
  }));
}

/** False while the character holds a transformation form. */
export function canCastDomain(c: CharacterSheet): boolean {
  return !c.effects.some(isTransformationEffect);
}

/** The blocker of a domain spell while transformed (`sheet.blocked.transformedDomainSpell`, naming the form). */
export function domainCastBlocker(c: CharacterSheet): string | null {
  return canCastDomain(c) ? null : sharedText('sheet.blocked.transformedDomainSpell', { form: transformationLabel(c) ?? '' });
}
