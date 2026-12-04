// Converting v1 automation that cannot run live as v2 yet, by what it uses. Shared by the one-time data migration
// (data-migration.ts, task Q3), the Customize copy conversion (daggerheart/customized-copies.ts, task Q2) and the browser's
// on-load conversion of stored copies (daggerheart/stored-copies.ts, task Q1), so none converts what the retired
// maintained-catalog rewrite (task R3) held back. Browser-safe (no Node imports).

import { isObject } from './diagnostics';

/**
 * Task RD1: the fields of a v1 downtime or rest action, and of a rest benefit, whose converted v2 form the rest dialog runs
 * (daggerheart/rest-v2.ts: requirements, costs, uses, track and pool changes, effects, item use, tables and reports). v1's rest ignores
 * a roll, a sent roll, damage and an amount dialog of such an action; their v2 forms ask for them, so an entry using one stays v1.
 */
const REST_ACTION_FIELDS = new Set(['id', 'label', 'texts', 'timing', 'downtime', 'steps', 'cost', 'costConditions', 'uses', 'usesSource',
  'deferSourceUse', 'requiresEffect', 'excludesEffect', 'requiresFeature', 'excludesFeature', 'requiresResource', 'resourceEmpty',
  'minimumHope', 'requiresZeroHope', 'loadoutDomain', 'endEffect', 'toggleEffect', 'report', 'table', 'keepItem', 'confirm', 'chatOnly',
  // Task J5: the paired mutagen choices (asked by the dialog's `choose` steps).
  'mutagens',
  // Rest benefit fields (RestBenefit) the converter reads as declarations or conditions.
  'rest', 'move', 'bonus', 'condition', 'defaultOn', 'extraMoves', 'reroll',
  // Task RD2: the item a benefit uses up and the Hope it needs as the rest starts (run by the rest dialog).
  'consumeItem', 'minHope',
  // Task I6: the ancestry choice, whose choices the rest dialog asks before the rest and whose replacement it applies.
  'ancestryChoice',
  // Task Z2: an ally benefit (the dialog asks for the ally; the host applies its operations) and a cast before the rest.
  'chooseAlly', 'castBeforeRest', 'refreshUses']);
/** v1 step operations and resources the rest dialog applies (`change`, `applyEffect` of the resting character). */
const REST_STEP_OPS = new Set(['gain', 'clear', 'mark', 'effect']);
const REST_STEP_RESOURCES = new Set(['scars', 'permanentHp', 'gold']);

function restActionHeld(action: Record<string, unknown>): boolean {
  // Task Z2: v1's host grants an ally benefit (`hostOwned` beside `chooseAlly` only says so).
  if (Object.keys(action).some(key => !REST_ACTION_FIELDS.has(key) && !(key === 'hostOwned' && action.chooseAlly === true))) return true;
  const steps = [...Array.isArray(action.steps) ? action.steps : [],
    ...isObject(action.table) && Array.isArray(action.table.outcomes) ? action.table.outcomes.flatMap(outcome => isObject(outcome) && Array.isArray(outcome.steps) ? outcome.steps : []) : []];
  return steps.some(step => !isObject(step) || typeof step.op !== 'string' || !REST_STEP_OPS.has(step.op)
    || typeof step.resource === 'string' && REST_STEP_RESOURCES.has(step.resource));
}

/**
 * Converting entries that cannot run live as v2 yet, by what their v1 automation uses, each with its named reason. A rule
 * is removed by the task that makes the live path read the v2 form.
 */
export const HOLD_BACK_RULES: ReadonlyArray<{ reason: string; holds: (v1Entry: unknown) => boolean }> = [
  {
    // Task RD1: the rest dialog lists v2 downtime actions and rest choices and runs their steps (rest-v2.ts); a downtime or rest action
    // or rest benefit with a field the rest ignores in v1 but whose v2 form asks for something (a roll, an amount, damage) stays v1.
    reason: 'rest/downtime action: the rest dialog runs only the requirements, costs, uses, changes, effects, tables and reports of a v2 downtime move or rest choice (a roll, sent roll, damage or amount dialog of one stays v1)',
    holds: entry => someObject(entry, value => ['actions', 'conditionalActions'].some(key => Array.isArray(value[key])
      && (value[key] as unknown[]).some(action => isObject(action) && typeof action.timing === 'string' && action.timing !== 'action' && restActionHeld(action)))
      || isObject(value.rest) && Array.isArray(value.rest.passives) && value.rest.passives.some(benefit => isObject(benefit) && restActionHeld(benefit))),
  },
];

function someObject(value: unknown, test: (value: Record<string, unknown>) => boolean): boolean {
  if (Array.isArray(value)) return value.some(item => someObject(item, test));
  if (!isObject(value)) return false;
  return test(value) || Object.values(value).some(item => someObject(item, test));
}

/** The first `HOLD_BACK_RULES` reason that holds a converting v1 entry (or sheet row) on v1, if any. */
export function holdBackRuleReason(v1Entry: unknown): string | undefined {
  return HOLD_BACK_RULES.find(rule => rule.holds(v1Entry))?.reason;
}
