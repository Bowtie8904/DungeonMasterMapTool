// Task CE1: where a step may appear (the step picker's disabled steps and their reasons), read from the descriptors' placements.
// The placements mirror the validator's context rules; contexts.test.ts runs the validator on maintained steps in every rule kind
// to keep them in step.

import type { Category, Rule, Trigger } from '../automation-v2/schema';
import { STEPS, VALUE_WORDS } from './descriptors';
import type { Placement, RuleContext } from './types';

/** The rule kind a trigger makes, as the validator tells them apart (`restRule`: a downtime or rest action is `downtime`). */
export function ruleContext(trigger: Trigger): RuleContext {
  switch (trigger.type) {
    case 'passive': case 'claim': case 'watch': return trigger.type;
    case 'action': return trigger.timing === 'downtime' || trigger.timing === 'rest' ? 'downtime' : 'action';
    case 'roll': return trigger.phase === 'before' ? 'rollBefore' : 'rollAfter';
    case 'event': return `event:${trigger.event}`;
  }
}

/** Where a new step would go: the rule's kind, whether the rule has an "Only if" condition, nesting and the entry's category. */
export interface StepPlace {
  context: RuleContext;
  conditional?: boolean;
  /** Inside "If…", "For each…" or a table row rather than directly in the rule. */
  nested?: boolean;
  category?: Category;
}

export function placeOf(rule: Pick<Rule, 'trigger' | 'condition'>, nested = false, category?: Category): StepPlace {
  return { context: ruleContext(rule.trigger), conditional: rule.condition !== undefined, nested, ...category && { category } };
}

/** Whether `placement` allows `where`; the placement's plain-words reason when it does not. */
export function placementProblem(placement: Placement, where: StepPlace): string | undefined {
  if (!placement.in.includes(where.context)) return placement.reason;
  if (placement.unconditional && where.context === 'passive' && where.conditional) return placement.reason;
  if (where.nested && (placement.topLevel === true || Array.isArray(placement.topLevel) && placement.topLevel.includes(where.context)))
    return placement.reason;
  if (placement.categories && where.category !== undefined && !placement.categories.includes(where.category)) return placement.reason;
  return undefined;
}

/** Why a step type cannot be added at `where` (undefined: it can), for the step picker's disabled entries. */
export function stepUnavailable(type: string, where: StepPlace): string | undefined {
  const descriptor = STEPS[type];
  return descriptor ? placementProblem(descriptor.placement, where) : VALUE_WORDS.unknownStep;
}

/** The step types that can be added at `where`, in descriptor order. */
export function availableSteps(where: StepPlace): string[] {
  return Object.keys(STEPS).filter(type => stepUnavailable(type, where) === undefined);
}
