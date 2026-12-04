// Validators of the steps that change resources, counters, state and inventory.

import { reject } from '../../diagnostics';
import { CURRENT_TRACKS, UNSPENDABLE_TRACKS, type Step, type ValueType } from '../../schema';
import type { Context, StepPlace } from '../scope';
import type { Checker } from '../checker';

export function checkSetState(v: Checker, step: Extract<Step, { type: 'setState' }>, at: string, context: Context, _place: StepPlace): void {
  const type = context.declared.states.get(step.state);
  if (!type) reject(`${at}/state`, 'reference', `Undeclared state "${step.state}"`);
  const optional = typeof type === 'object' && 'optional' in type;
  // Only an optional state can be cleared; a set always stores a value of the state's own type.
  if (step.clear) {
    if (!optional) reject(`${at}/clear`, 'state', `Only an optional state can be cleared; "${step.state}" is not optional`);
  } else v.value(step.value!, `${at}/value`, context, optional ? type.optional : type);
}

export function checkChangeFear(v: Checker, step: Extract<Step, { type: 'changeFear' }>, at: string, context: Context, _place: StepPlace): void {
  v.value(step.amount, `${at}/amount`, context, 'number');
}

export function checkSpendOrChange(v: Checker, step: Extract<Step, { type: 'spend' | 'change' }>, at: string, context: Context, place: StepPlace): ValueType | undefined {
  v.resource(step.resource, `${at}/resource`, context);
  if (step.type === 'spend' && 'track' in step.resource && UNSPENDABLE_TRACKS.includes(step.resource.track))
    reject(`${at}/resource/track`, 'resource', 'Scars and permanently marked HP cannot pay a cost');
  if (step.type === 'change' && 'track' in step.resource && step.resource.track === 'permanentHp' && step.operation !== 'mark')
    reject(`${at}/operation`, 'resource', 'Permanently marked HP can only be marked');
  if (step.type === 'change' && 'track' in step.resource
      && (step.operation === 'gain') !== CURRENT_TRACKS.includes(step.resource.track) && step.operation !== 'clear' && step.operation !== 'set')
    reject(`${at}/operation`, 'resource', 'Gain Hope; mark HP, Stress or Armor. Use clear or set explicitly for other changes');
  if (step.type === 'spend' && step.preview !== undefined) {
    if (!place.topLevel || context.trigger?.type !== 'roll' || context.trigger.phase !== 'before')
      reject(`${at}/preview`, 'preview', 'spend.preview is only honored on top-level spends of a before-roll option rule (it changes the roll row cost text)');
    v.value(step.preview, `${at}/preview`, context, 'number');
  }
  if (step.amount !== 'all') v.value(step.amount, `${at}/amount`, context, 'number');
  else if (step.type === 'change' && !['clear', 'mark'].includes(step.operation))
    reject(`${at}/amount`, 'amount', '"all" is only defined for clear or mark');
  if (step.type === 'change' && step.target) {
    v.value(step.target, `${at}/target`, context, 'actor');
    if (!('track' in step.resource))
      reject(`${at}/resource`, 'resource', 'Cross-actor changes require an explicit core track, not a source-local resource');
  }
  if (step.type === 'change') return 'number';
  return undefined;
}

export function checkUse(_v: Checker, step: Extract<Step, { type: 'use' }>, at: string, context: Context, _place: StepPlace): void {
  if (!context.declared.counters.has(step.counter)) reject(`${at}/counter`, 'reference', `Undeclared counter "${step.counter}"`);
}

export function checkConsumeItem(v: Checker, step: Extract<Step, { type: 'consumeItem' }>, at: string, context: Context, _place: StepPlace): void {
  v.value(step.amount, `${at}/amount`, context, 'number');
}
