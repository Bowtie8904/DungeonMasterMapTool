// Validators of the steps that ask the player: choose, selectTargets, selectEntities, selectDice and requestAmount.

import { reject } from '../../diagnostics';
import { ROLL_DIE } from '../../expression';
import type { Step, ValueType } from '../../schema';
import { inlineRule, INLINE_CONTEXT } from '../contexts';
import { type Context, type StepPlace, fork } from '../scope';
import type { Checker } from '../checker';

export function checkRequestAmount(v: Checker, step: Extract<Step, { type: 'requestAmount' }>, at: string, context: Context, place: StepPlace): ValueType | undefined {
  if (step.inline && (!place.topLevel || !inlineRule(context.trigger)
      || place.siblings.slice(0, place.index).some(previous => !((previous.type === 'requestAmount' || previous.type === 'choose') && previous.inline))))
    reject(`${at}/inline`, 'presentation', INLINE_CONTEXT);
  if (!step.inline && (step.costSuffix !== undefined || step.bonusSuffix !== undefined
      || step.default !== undefined || step.initialFrom !== undefined))
    reject(at, 'presentation', 'Amount preview and default settings require an inline control');
  if (step.submit !== undefined && (typeof step.submit !== 'string' || !step.submit.trim()))
    reject(`${at}/submit`, 'value', 'submit must be a nonblank label');
  v.bounds(step, at, context, undefined, 'Require min <= max');
  return 'number';
}

export function checkSelectDice(v: Checker, step: Extract<Step, { type: 'selectDice' }>, at: string, context: Context, _place: StepPlace): ValueType | undefined {
  v.value(step.roll, `${at}/roll`, context, 'roll');
  if (step.where !== undefined) v.value(step.where, `${at}/where`, { ...context, scope: { ...context.scope, die: ROLL_DIE } }, 'boolean');
  return { array: 'number', maxItems: v.bounds(step, at, context, 1000, 'Dice maximum must be at least the minimum') };
}

export function checkChoose(v: Checker, step: Extract<Step, { type: 'choose' }>, at: string, context: Context, place: StepPlace): ValueType | undefined {
  let limit: number;
  if (step.inline && (!place.topLevel || !inlineRule(context.trigger)
      || place.siblings.slice(0, place.index).some(previous => !((previous.type === 'requestAmount' || previous.type === 'choose') && previous.inline))))
    reject(`${at}/inline`, 'presentation', INLINE_CONTEXT);
  if (step.inline && (!step.options || step.min !== 1 || step.max !== 1
      || step.options.some(option => option.condition !== undefined)))
    reject(`${at}/inline`, 'presentation', 'An inline choice needs unconditional explicit options and exactly one selection');
  if (step.inline?.default !== undefined) {
    if (typeof step.inline.default === 'object') v.value(step.inline.default, `${at}/inline/default`, context, 'string');
    else if (!step.options?.some(option => option.id === step.inline?.default))
      reject(`${at}/inline/default`, 'choice', 'The default must be an available option ID');
  }
  if (step.options) {
    limit = step.options.length;
    const ids = new Set<string>();
    step.options.forEach((option, j) => {
      if (ids.has(option.id)) reject(`${at}/options/${j}/id`, 'duplicate', `Duplicate choice "${option.id}"`);
      ids.add(option.id);
      if (option.condition !== undefined) v.value(option.condition, `${at}/options/${j}/condition`, context, 'boolean');
      if (option.detail !== undefined) {
        if (!step.inline) reject(`${at}/options/${j}/detail`, 'presentation', 'Choice details require an inline control');
        v.value(option.detail, `${at}/options/${j}/detail`, context, 'number');
      }
    });
    if (step.optionsFrom) reject(`${at}/optionsFrom`, 'choice', 'Use either options or optionsFrom, not both');
  } else {
    const from = step.optionsFrom;
    if (!from) reject(at, 'choice', 'A choice requires options or optionsFrom');
    const type = v.value(from.collection, `${at}/optionsFrom/collection`, context);
    if (typeof type === 'string' || !('array' in type))
      reject(`${at}/optionsFrom/collection`, 'type', 'Data-driven options require a bounded collection');
    limit = type.maxItems;
    const child = fork(context);
    v.binding(from.item, type.array, `${at}/optionsFrom/item`, child, 'locals');
    v.value(from.id, `${at}/optionsFrom/id`, child, 'string');
    v.value(from.label, `${at}/optionsFrom/label`, child, 'string');
    if (from.condition !== undefined) v.value(from.condition, `${at}/optionsFrom/condition`, child, 'boolean');
  }
  return { array: 'string', maxItems: v.bounds(step, at, context, limit, 'Require min <= max <= number of distinct options') };
}

export function checkSelectTargets(v: Checker, step: Extract<Step, { type: 'selectTargets' }>, at: string, context: Context, _place: StepPlace): ValueType | undefined {
  const bound = v.bounds(step, at, context, undefined, 'Target maximum must be at least the minimum');
  if (step.filter !== undefined)
    v.value(step.filter, `${at}/filter`, { ...context, scope: { ...context.scope, candidate: 'actor' } }, 'boolean');
  return { array: 'actor', maxItems: bound };
}

export function checkSelectEntities(v: Checker, step: Extract<Step, { type: 'selectEntities' }>, at: string, context: Context, _place: StepPlace): ValueType | undefined {
  if (!context.declared.entities.has(step.kind))
    reject(`${at}/kind`, 'reference', `No createEntity step of this source creates "${step.kind}" entities`);
  const bound = v.bounds(step, at, context, undefined, 'Entity maximum must be at least the minimum');
  if (step.filter !== undefined)
    v.value(step.filter, `${at}/filter`, { ...context, scope: { ...context.scope, candidate: 'entity' } }, 'boolean');
  return { array: 'entity', maxItems: bound };
}
