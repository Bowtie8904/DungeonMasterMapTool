// Validators of a source's entity steps: createEntity, updateEntity, removeEntity and summonEntities.

import { pointer } from '../../../core/util/json';
import { reject } from '../../diagnostics';
import type { Step, ValueType } from '../../schema';
import type { Context, StepPlace } from '../scope';
import type { Checker } from '../checker';

export function checkSummonEntities(v: Checker, step: Extract<Step, { type: 'summonEntities' }>, at: string, context: Context, _place: StepPlace): void {
  v.value(step.count, `${at}/count`, context, 'number');
}

export function checkCreateEntity(v: Checker, step: Extract<Step, { type: 'createEntity' }>, at: string, context: Context, _place: StepPlace): ValueType | undefined {
  for (const [key, value] of Object.entries(step.stats)) v.value(value, pointer(`${at}/stats`, key), context, 'number');
  return 'entity';
}

export function checkUpdateEntity(v: Checker, step: Extract<Step, { type: 'updateEntity' }>, at: string, context: Context, _place: StepPlace): void {
  v.value(step.entity, `${at}/entity`, context, 'entity');
  for (const [key, value] of Object.entries(step.stats)) {
    if (context.stats && !context.stats.has(key))
      reject(pointer(`${at}/stats`, key), 'reference', `No createEntity step of this source declares the stat "${key}"`);
    v.value(value, pointer(`${at}/stats`, key), context, 'number');
  }
}

export function checkRemoveEntity(v: Checker, step: Extract<Step, { type: 'removeEntity' }>, at: string, context: Context, _place: StepPlace): void {
  v.value(step.entity, `${at}/entity`, context, 'entity');
}
