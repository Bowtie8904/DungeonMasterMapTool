// Control-flow step handlers: declarations, require, let, branch, forEach, call and handler.

import { formatText } from '../../../core/util/text-template';
import { ABSENT, adapt, describe, evaluateValue, MAX_RUNTIME_ITEMS, type RuntimeValue } from '../../evaluate';
import type { Step, Template, Value, ValueType } from '../../schema';
import { type HandlerApi, type Operation, RuntimeFailure, Cancelled, type Frame, child } from '../context';
import type { Execution } from '../execution';

/** A declaration (`resource`, `bindPool`, `counter`, `state`) is read from its rule, never run; it is checked for its place. */
export function declarationStep(ex: Execution, frame: Frame, _step: Step, path: string): undefined {
  if (frame.template || frame.depth !== 1)
    ex.fail(frame, path, 'declaration', 'Declarations belong directly in an unconditional passive rule');
  return undefined;
}

export function requireStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'require' }>, path: string): undefined {
  if (!ex.boolean(frame, step.when, `${path}/when`))
    ex.fail(frame, path, 'unavailable', formatText(step.unavailable, { source: frame.source.name }));
  return undefined;
}

export function letStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'let' }>, path: string): RuntimeValue {
  return ex.value(frame, step.value, `${path}/value`);
}

export async function branchStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'branch' }>, path: string): Promise<undefined> {
  const condition = ex.boolean(frame, step.condition, `${path}/condition`);
  if (condition) await ex.steps(child(frame), step.then, `${path}/then`);
  else if (step.else) await ex.steps(child(frame), step.else, `${path}/else`);
  return undefined;
}

export async function forEachStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'forEach' }>, path: string): Promise<RuntimeValue | undefined> {
  const list = forEachItems(ex, frame, step, path);
  const collected: RuntimeValue[] = [];
  for (const [position, item] of list.entries()) {
    const body = child(frame);
    body.locals.set(step.item, item);
    if (step.index !== undefined) body.locals.set(step.index, position);
    await ex.steps(body, step.steps, `${path}/steps`);
    if (step.collect !== undefined) collected.push(ex.value(body, step.collect, `${path}/collect`));
  }
  return step.collect === undefined ? undefined : Object.freeze(collected);
}

/**
 * A `forEach` that only collects (no body steps) evaluated synchronously, for the code-owned pipelines that read a
 * rule's steps as declarations (the damage resolution's consequences).
 */
export function collectItems(ex: Execution, frame: Frame, step: Extract<Step, { type: 'forEach' }>, path: string): readonly RuntimeValue[] {
  const list = forEachItems(ex, frame, step, path);
  if (step.steps.length || step.collect === undefined)
    ex.fail(frame, path, 'collect', 'The damage resolution applies only a forEach that collects values and has no steps');
  return list.map((item, position) => {
    const body = child(frame);
    body.locals.set(step.item, item);
    if (step.index !== undefined) body.locals.set(step.index, position);
    return ex.value(body, step.collect!, `${path}/collect`);
  });
}

/** The checked collection of a `forEach`, shared by the workflow and passive-stat paths. */
export function forEachItems(ex: Execution, frame: Frame, step: Extract<Step, { type: 'forEach' }>, path: string): readonly RuntimeValue[] {
  const items = ex.value(frame, step.collection, `${path}/collection`);
  if (!Array.isArray(items)) ex.fail(frame, `${path}/collection`, 'type', `Expected a collection, got ${describe(items)}`);
  const list = items as readonly RuntimeValue[];
  if (!Number.isInteger(step.maxIterations) || step.maxIterations < 1 || step.maxIterations > MAX_RUNTIME_ITEMS)
    ex.fail(frame, `${path}/maxIterations`, 'limit', `maxIterations must be 1-${MAX_RUNTIME_ITEMS}`);
  if (list.length > step.maxIterations)
    ex.fail(frame, `${path}/collection`, 'limit', `The collection has ${list.length} items, more than maxIterations ${step.maxIterations}`);
  if (frame.locals.has(step.item)) ex.fail(frame, `${path}/item`, 'duplicate', `"locals.${step.item}" already exists`);
  if (step.index !== undefined && (step.index === step.item || frame.locals.has(step.index)))
    ex.fail(frame, `${path}/index`, 'duplicate', `"locals.${step.index}" already exists`);
  if ((step.collect === undefined) !== (step.as === undefined))
    ex.fail(frame, path, 'collect', 'collect and as must be used together');
  return list;
}

/** Evaluates arguments against exact parameters; omitted optionals become absent. */
export function evaluateArguments(ex: Execution, frame: Frame, args: Record<string, Value>, parameters: Record<string, ValueType>, path: string,
  what: string): Record<string, RuntimeValue> {
  if (typeof args !== 'object' || args === null || Array.isArray(args)) ex.fail(frame, path, 'argument', 'Arguments must be an object');
  const unknown = Object.keys(args).find(key => !Object.hasOwn(parameters, key));
  if (unknown !== undefined) ex.fail(frame, `${path}/${unknown}`, 'argument', `${what} has no parameter "${unknown}"`);
  const out: Record<string, RuntimeValue> = {};
  for (const [name, type] of Object.entries(parameters)) {
    if (!Object.hasOwn(args, name)) {
      if (typeof type === 'object' && 'optional' in type) { out[name] = ABSENT; continue; }
      ex.fail(frame, `${path}/${name}`, 'argument', `Missing argument "${name}" for ${what}`);
    }
    out[name] = ex.at(frame, `${path}/${name}`, () =>
      adapt(evaluateValue(args[name], ex.env(frame), type), type, `Argument "${name}"`));
  }
  return out;
}

export async function callStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'call' }>, path: string): Promise<RuntimeValue | undefined> {
  const { template, inner, base } = templateFrame(ex, frame, step, path);
  await ex.steps(inner, template.steps, `${base}/steps`);
  return templateResult(ex, template, inner, base);
}

/** Resolves a template call and evaluates its arguments, shared by the workflow and passive-stat paths. */
export function templateFrame(ex: Execution, frame: Frame, step: Extract<Step, { type: 'call' }>, path: string): { template: Template; inner: Frame; base: string } {
  const template = ex.templates.get(step.template);
  if (!template) return ex.fail(frame, `${path}/template`, 'reference', `Unknown template "${step.template}"`);
  if (frame.calls.includes(template.id))
    ex.fail(frame, `${path}/template`, 'cycle', `Template cycle: ${[...frame.calls, template.id].join(' -> ')}`);
  const params = evaluateArguments(ex, frame, step.args, template.parameters, `${path}/args`, `template "${template.id}"`);
  const inner: Frame = { source: frame.source, template: template.id, params, results: new Map(), locals: new Map(),
    trigger: frame.trigger, depth: frame.depth + 1, calls: [...frame.calls, template.id], caller: frame.rule ?? frame.caller };
  return { template, inner, base: `/templates/${template.id}` };
}

export function templateResult(ex: Execution, template: Template, inner: Frame, base: string): RuntimeValue | undefined {
  if (!template.returns) return undefined;
  return ex.value(inner, template.returns.value, `${base}/returns/value`, template.returns.type);
}

export async function handlerStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'handler' }>, path: string): Promise<RuntimeValue | undefined> {
  const handlers = ex.ctx.handlers ?? {};
  if (!Object.hasOwn(handlers, step.handler))
    return ex.fail(frame, `${path}/handler`, 'handler', `No registered handler "${step.handler}"`);
  const registered = handlers[step.handler];
  const args = Object.freeze(evaluateArguments(ex, frame, step.args, registered.signature.parameters, `${path}/args`, `handler "${step.handler}"`));
  const api: HandlerApi = {
    actor: ex.ctx.actor,
    source: { key: frame.source.key, id: frame.source.id, name: frame.source.name, category: frame.source.category },
    emit: operation => {
      if (typeof operation?.type !== 'string') ex.fail(frame, path, 'handler', `Handler "${step.handler}" emitted an operation without a type`);
      ex.emit(structuredClone(operation) as Operation);
    },
    consume: steps => ex.charge(frame, path, steps),
  };
  let output: RuntimeValue | undefined;
  try { output = await registered.run(args, api); }
  catch (error) {
    if (error instanceof RuntimeFailure || error instanceof Cancelled) throw error;
    ex.fail(frame, path, 'handler', `Handler "${step.handler}" failed: ${error instanceof Error ? error.message : String(error)}`);
  }
  const type = registered.signature.output;
  if (!type) {
    if (output !== undefined) ex.fail(frame, path, 'handler', `Handler "${step.handler}" returned a value but declares no output`);
    return undefined;
  }
  if (output === undefined) ex.fail(frame, path, 'handler', `Handler "${step.handler}" returned nothing; it declares an output`);
  return ex.at(frame, path, () => adapt(output!, type, `Handler "${step.handler}" output`));
}
