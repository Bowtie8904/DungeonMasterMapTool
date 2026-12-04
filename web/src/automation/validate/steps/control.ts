// Validators of the control-flow steps: declarations, require, let, branch, forEach, call and handler.

import { reject } from '../../diagnostics';
import type { Step, ValueType } from '../../schema';
import { type Context, type StepPlace, fork, storable } from '../scope';
import type { Checker } from '../checker';

export function checkDeclaration(v: Checker, step: Extract<Step, { type: 'resource' | 'bindPool' | 'counter' | 'state' }>, at: string, context: Context, place: StepPlace): void {
  if (!place.topLevel || !context.trigger)
    reject(at, 'declaration', 'Declare resources, counters and state directly in an unconditional passive rule, not a workflow or template');
  if (step.type === 'bindPool' && step.display !== undefined) v.value(step.display, `${at}/display`, context, 'number');
  if (step.type === 'resource') {
    const initial = { ...context, scope: { ...context.scope, resources: { object: {} } } };
    v.value(step.initial, `${at}/initial`, initial, 'number');
    if (step.max !== undefined) v.value(step.max, `${at}/max`, context, 'number');
    if (typeof step.initial === 'number' && typeof step.max === 'number' && step.initial > step.max)
      reject(`${at}/initial`, 'bounds', 'Initial value exceeds the resource maximum');
    if (step.reset?.to !== undefined) v.value(step.reset.to, `${at}/reset/to`, context, 'number');
    if (step.loss !== undefined) v.value(step.loss, `${at}/loss`, context, 'number');
    if (step.display !== undefined) v.value(step.display, `${at}/display`, context, 'number');
    if (step.groupMax !== undefined) {
      if (step.group === undefined) reject(`${at}/groupMax`, 'resource', 'groupMax requires group');
      v.value(step.groupMax, `${at}/groupMax`, context, 'number');
    }
    if (step.while !== undefined) {
      // The lifecycle zeroes the shared pool, the only place a while-bound resource is stored.
      if (step.pool === undefined) reject(`${at}/while`, 'resource', 'A resource with a while condition must share a pool');
      v.value(step.while, `${at}/while`, context, 'boolean');
    }
    // The host empties the character pool, the only place such a resource is stored.
    if (step.emptiesOffLoadout !== undefined && step.pool === undefined)
      reject(`${at}/emptiesOffLoadout`, 'resource', 'A resource that empties off the loadout must share a pool');
  } else if (step.type === 'counter') v.value(step.max, `${at}/max`, context, 'number');
  else if (step.type === 'state') {
    const initial = { ...context, scope: { ...context.scope, state: { object: {} } } };
    if (step.initial !== undefined) v.value(step.initial, `${at}/initial`, initial, storable(step.valueType));
    if (step.max !== undefined) {
      if (step.valueType !== 'number') reject(`${at}/max`, 'state', 'Only a number state can have a maximum');
      v.value(step.max, `${at}/max`, context, 'number');
      if (typeof step.max === 'number' && step.max < 0) reject(`${at}/max`, 'bounds', 'The state maximum cannot be negative');
    }
  }
}

export function checkRequire(v: Checker, step: Extract<Step, { type: 'require' }>, at: string, context: Context, _place: StepPlace): void {
  v.value(step.when, `${at}/when`, context, 'boolean');
  if (typeof step.unavailable !== 'string' || !step.unavailable.trim())
    reject(`${at}/unavailable`, 'value', 'unavailable must be a nonblank message');
}

export function checkLet(v: Checker, step: Extract<Step, { type: 'let' }>, at: string, context: Context, _place: StepPlace): ValueType | undefined {
  return v.value(step.value, `${at}/value`, context);
}

export function checkBranch(v: Checker, step: Extract<Step, { type: 'branch' }>, at: string, context: Context, _place: StepPlace): void {
  v.value(step.condition, `${at}/condition`, context, 'boolean');
  v.steps(step.then, `${at}/then`, fork(context));
  v.steps(step.else ?? [], `${at}/else`, fork(context));
}

export function checkForEach(v: Checker, step: Extract<Step, { type: 'forEach' }>, at: string, context: Context, _place: StepPlace): ValueType | undefined {
  const type = v.value(step.collection, `${at}/collection`, context);
  if (typeof type === 'string' || !('array' in type)) reject(`${at}/collection`, 'type', 'Iteration requires a bounded collection');
  if ((step.collect === undefined) !== (step.as === undefined))
    reject(`${at}/${step.collect === undefined ? 'collect' : 'as'}`, 'collect', 'collect and as must be used together');
  const child = fork(context);
  v.binding(step.item, type.array, `${at}/item`, child, 'locals');
  // The item's zero-based position.
  if (step.index !== undefined) v.binding(step.index, 'number', `${at}/index`, child, 'locals');
  v.steps(step.steps, `${at}/steps`, child);
  if (step.collect !== undefined)
    return { array: v.value(step.collect, `${at}/collect`, child), maxItems: step.maxIterations };
  return undefined;
}

export function checkCall(v: Checker, step: Extract<Step, { type: 'call' }>, at: string, context: Context, _place: StepPlace): ValueType | undefined {
  const template = v.templates.get(step.template);
  if (!template) reject(`${at}/template`, 'reference', `Unknown template "${step.template}"`);
  v.arguments(step.args, template.value.parameters, `${at}/args`, context);
  v.templateContext(step.template, context.trigger, `${at}/template`, context.inventory);
  return template.value.returns?.type;
}

export function checkHandler(v: Checker, step: Extract<Step, { type: 'handler' }>, at: string, context: Context, _place: StepPlace): ValueType | undefined {
  if (!Object.hasOwn(v.handlers, step.handler))
    reject(`${at}/handler`, 'handler', `No registered handler "${step.handler}"; a catalog cannot supply executable code`);
  const signature = v.handlers[step.handler];
  v.arguments(step.args, signature.parameters, `${at}/args`, context);
  return signature.output;
}
