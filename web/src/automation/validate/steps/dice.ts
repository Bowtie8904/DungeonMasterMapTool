// Validators of the steps that roll or change dice.

import { reject } from '../../diagnostics';
import { ROLL_DIE } from '../../expression';
import type { Step, ValueType } from '../../schema';
import { type Context, type StepPlace, fork } from '../scope';
import type { Checker } from '../checker';

export function checkRoll(v: Checker, step: Extract<Step, { type: 'roll' }>, at: string, context: Context, _place: StepPlace): ValueType | undefined {
  v.dice(step.dice, `${at}/dice`, context); return 'roll';
  return undefined;
}

export function checkChatRoll(v: Checker, step: Extract<Step, { type: 'chatRoll' }>, at: string, context: Context, _place: StepPlace): ValueType | undefined {
  v.dice(step.dice, `${at}/dice`, context); return 'number';
  return undefined;
}

export function checkTable(v: Checker, step: Extract<Step, { type: 'table' }>, at: string, context: Context, _place: StepPlace): ValueType | undefined {
  v.dice(step.dice, `${at}/dice`, context);
  const ranges: { min: number; max: number }[] = [];
  step.outcomes.forEach((outcome, j) => {
    const max = outcome.max ?? outcome.min;
    if (max < outcome.min) reject(`${at}/outcomes/${j}/max`, 'bounds', 'Outcome maximum must be at least its minimum');
    if (ranges.some(range => outcome.min <= range.max && max >= range.min))
      reject(`${at}/outcomes/${j}/min`, 'bounds', 'Table outcome ranges must not overlap');
    ranges.push({ min: outcome.min, max });
    v.steps(outcome.steps ?? [], `${at}/outcomes/${j}/steps`, fork(context));
  });
  return 'number';
}

export function checkDamageRoll(v: Checker, step: Extract<Step, { type: 'damageRoll' }>, at: string, context: Context, _place: StepPlace): ValueType | undefined {
  v.dice(step.dice, `${at}/dice`, context);
  return 'roll';
}

export function checkDamageDice(v: Checker, step: Extract<Step, { type: 'damageDice' }>, at: string, context: Context, _place: StepPlace): ValueType | undefined {
  // `each` counts every hit, so it needs the success face that makes a die a hit.
  if (step.each !== undefined && step.success === undefined) reject(`${at}/each`, 'value', 'each requires success');
  v.dice(step.dice, `${at}/dice`, context);
  return 'roll';
}

export function checkEditDice(v: Checker, step: Extract<Step, { type: 'editDice' }>, at: string, context: Context, _place: StepPlace): ValueType | undefined {
  v.value(step.roll, `${at}/roll`, context, 'roll');
  v.value(step.where, `${at}/where`, { ...context, scope: { ...context.scope, die: ROLL_DIE } }, 'boolean');
  if (step.operation === 'set') {
    if (step.value === undefined) reject(`${at}/value`, 'value', 'Setting a die requires a value');
    v.value(step.value, `${at}/value`, { ...context, scope: { ...context.scope, die: ROLL_DIE } }, 'number');
  } else if (step.value !== undefined) reject(`${at}/value`, 'value', 'Only set accepts an explicit die value');
  return 'roll';
}

export function checkRepostRoll(v: Checker, step: Extract<Step, { type: 'repostRoll' }>, at: string, context: Context, _place: StepPlace): ValueType | undefined {
  // The dice of the posted roll the player may remove; the rule's own steps only (see templateContext).
  v.value(step.where, `${at}/where`, { ...context, scope: { ...context.scope, die: ROLL_DIE } }, 'boolean');
  if (step.consequence !== undefined && /[{}]/.test(step.consequence.replaceAll('{result}', '')))
    reject(`${at}/consequence`, 'value', 'A consequence can only contain the {result} placeholder');
  return 'number';
}
