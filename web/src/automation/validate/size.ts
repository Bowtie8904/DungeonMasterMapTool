// The expanded size and depth of workflows (templates, effects and loops counted as they run), within the runtime's limits.

import { pointer } from '../../core/util/json';
import { reject } from '../diagnostics';
import type { Automation, Effect, Rule, Step } from '../schema';
import { definitionShapes, definitionKind } from './shapes';
import type { Checker } from './checker';

export const MAX_EXPANDED_STEPS = 10000;
export const MAX_WORKFLOW_DEPTH = 32;

export function templateSize(v: Checker, id: string, path: string, stack: string[]): { count: number; depth: number } {
  if (stack.includes(id)) reject(path, 'cycle', `Template cycle: ${[...stack, id].join(' -> ')}`);
  const cached = v.sizes.get(id);
  if (cached) return cached;
  const template = v.templates.get(id);
  if (!template) reject(path, 'reference', `Unknown template "${id}"`);
  if (stack.length >= MAX_WORKFLOW_DEPTH) reject(path, 'limit', `Template depth exceeds ${MAX_WORKFLOW_DEPTH}`);
  const size = measureSteps(v, template.value.steps, `${template.path}/steps`, [...stack, id]);
  v.sizes.set(id, size);
  return size;
}

/** An effect's own automation and the automation of each feature it grants. */
export function effectSize(v: Checker, effect: Effect, path: string, stack: string[]): { count: number; depth: number } {
  const own = automationSize(v, effect.automation, `${path}/automation`, stack);
  const features = featuresSize(v, effect.features, `${path}/features`, stack);
  return { count: own.count + features.count, depth: Math.max(own.depth, features.depth) };
}

export function featuresSize(v: Checker, features: readonly { automation?: Automation }[] | undefined, path: string, stack: string[]): { count: number; depth: number } {
  let size = { count: 0, depth: 0 };
  (features ?? []).forEach((feature, i) => {
    const next = automationSize(v, feature.automation, `${path}/${i}/automation`, stack);
    size = { count: size.count + next.count, depth: Math.max(size.depth, next.depth) };
  });
  return size;
}

export function automationSize(v: Checker, automation: Automation | undefined, path: string, stack: string[]): { count: number; depth: number } {
  let size = { count: 0, depth: 0 };
  for (const [j, rule] of (automation?.rules ?? []).entries()) {
    const next = measureSteps(v, rule.steps, `${path}/rules/${j}/steps`, stack);
    size = { count: size.count + next.count, depth: Math.max(size.depth, next.depth) };
  }
  return size;
}

export function measureSteps(v: Checker, steps: Step[], path: string, stack: string[]): { count: number; depth: number } {
  let count = 0;
  let depth = 1;
  steps.forEach((step, i) => {
    const at = pointer(path, i);
    let size = { count: 0, depth: 0 };
    const exclusive = (alternatives: { count: number; depth: number }[]) =>
      ({ count: Math.max(0, ...alternatives.map(a => a.count)), depth: Math.max(0, ...alternatives.map(a => a.depth)) });
    if (step.type === 'call') size = templateSize(v, step.template, `${at}/template`, stack);
    else if (step.type === 'branch')
      size = exclusive([measureSteps(v, step.then, `${at}/then`, stack), measureSteps(v, step.else ?? [], `${at}/else`, stack)]);
    else if (step.type === 'table')
      size = exclusive(step.outcomes.map((outcome, j) => measureSteps(v, outcome.steps ?? [], `${at}/outcomes/${j}/steps`, stack)));
    else if (step.type === 'forEach') {
      size = measureSteps(v, step.steps, `${at}/steps`, stack);
      size = { ...size, count: size.count * step.maxIterations };
    } else if (step.type === 'applyEffect' || step.type === 'setMode')
      size = effectSize(v, step.effect, `${at}/effect`, stack);
    else if (step.type === 'form')
      size = featuresSize(v, step.features, `${at}/features`, stack);
    else if (step.type === 'attach') size = automationSize(v, step.automation, `${at}/automation`, stack);
    else if (step.type === 'handler' && Object.hasOwn(v.handlers, step.handler)) {
      for (const [name, type] of Object.entries(v.handlers[step.handler].parameters)) {
        const kind = definitionKind(type);
        const argument = step.args[name];
        if (!kind || argument === undefined || !(definitionShapes[kind] as (value: unknown) => boolean)(argument)) continue;
        const part = kind === 'effect'
          ? automationSize(v, (argument as unknown as Effect).automation, pointer(`${at}/args`, name), stack)
          : measureSteps(v, (argument as unknown as Rule).steps, `${pointer(`${at}/args`, name)}/steps`, stack);
        size = { count: size.count + part.count, depth: Math.max(size.depth, part.depth) };
      }
    }
    count += 1 + size.count;
    depth = Math.max(depth, 1 + size.depth);
    if (count > MAX_EXPANDED_STEPS) reject(at, 'limit', `Expanded workflow exceeds ${MAX_EXPANDED_STEPS} steps`);
    if (depth > MAX_WORKFLOW_DEPTH) reject(at, 'limit', `Workflow depth exceeds ${MAX_WORKFLOW_DEPTH}`);
  });
  return { count, depth };
}
