// Passive rules: the operations of passive rules, the passive stat folding the sheet's derived values use, and passive
// roll modifiers. These paths read the caller's state directly and never stage changes.

import { formatText } from '../../core/util/text-template';
import type { RollContextData, RuntimeValue } from '../evaluate';
import type { Step, Template, Trigger } from '../schema';
import { isPassiveRollModifier, MAX_WORKFLOW_DEPTH } from '../validate';
import { ruleText } from '../required-texts';
import { PASSIVE_ONLY_STEPS } from '../step-sets';
import { nestedStepLists } from '../step-tree';
import { diagnosticOf, runRule } from './api';
import { type RuntimeSource, type RuntimeContext, type RuntimeDiagnostic, type Operation, type Frame, child } from './context';
import { eventValue, type RollMeta, rollMatches } from './events';
import { contextProblem, Execution } from './execution';
import { forEachItems, templateFrame, templateResult } from './steps/control';
import { emitDeclaration } from './steps/pipeline';


/**
 * Runs passive steps synchronously, evaluating only `modify` and source-lifetime `grant` steps whose stat is in
 * `stats`. Other passive declarations are skipped unevaluated; `let`, `branch`, `forEach` and `call` run as usual.
 */
export function passiveStatSteps(ex: Execution, frame: Frame, steps: readonly Step[], path: string, stats: ReadonlySet<string>): void {
  if (frame.depth > MAX_WORKFLOW_DEPTH) ex.fail(frame, path, 'limit', `Workflow depth exceeds ${MAX_WORKFLOW_DEPTH}`);
  if (!Array.isArray(steps)) ex.fail(frame, path, 'value', 'Expected an ordered list of steps');
  for (const [i, step] of steps.entries()) {
    const at = `${path}/${i}`;
    ex.charge(frame, at, 1);
    if (typeof step !== 'object' || step === null || typeof step.type !== 'string')
      ex.fail(frame, at, 'value', 'Expected a step object with a type');
    const problem = contextProblem(step, frame.trigger, frame.source.inventory === true);
    if (problem) ex.fail(frame, at, 'context', problem);
    ex.bind(frame, step, at, passiveStatStep(ex, frame, step, at, stats));
  }
}

/** Runs the steps of a passive roll modifier rule (see `isPassiveRollModifier`), synchronously. */
export function passiveRollSteps(ex: Execution, frame: Frame, steps: readonly Step[], path: string): void {
  for (const [i, step] of steps.entries()) {
    const at = `${path}/${i}`;
    ex.charge(frame, at, 1);
    if (step.type !== 'rollModifier') ex.fail(frame, at, 'context', `${step.type} cannot run in a passive roll modifier`);
    emitDeclaration(ex, frame, step, at);
  }
}

export function passiveStatStep(ex: Execution, frame: Frame, step: Step, path: string, stats: ReadonlySet<string>): RuntimeValue | undefined {
  switch (step.type) {
    case 'resource': case 'bindPool': case 'counter': case 'state':
      if (frame.template || frame.depth !== 1)
        ex.fail(frame, path, 'declaration', 'Declarations belong directly in an unconditional passive rule');
      return undefined;
    case 'modify': case 'grant':
      if (stats.has(step.stat)) emitDeclaration(ex, frame, step, path);
      return undefined;
    // A generated weapon's own modifiers apply while it is the character's active weapon.
    case 'generatedWeapon':
      if (ex.ctx.generatedWeapon === step.name)
        (step.steps ?? []).forEach((modify, i) => {
          if (modify.type !== 'modify') ex.fail(frame, `${path}/steps/${i}`, 'context', 'A generated weapon applies only modify steps');
          if (stats.has(modify.stat)) emitDeclaration(ex, frame, modify, `${path}/steps/${i}`);
        });
      return undefined;
    case 'let': return ex.value(frame, step.value, `${path}/value`);
    case 'branch': {
      const condition = ex.boolean(frame, step.condition, `${path}/condition`);
      if (condition) passiveStatSteps(ex, child(frame), step.then, `${path}/then`, stats);
      else if (step.else) passiveStatSteps(ex, child(frame), step.else, `${path}/else`, stats);
      return undefined;
    }
    case 'forEach': {
      const list = forEachItems(ex, frame, step, path);
      const collected: RuntimeValue[] = [];
      for (const [position, item] of list.entries()) {
        const body = child(frame);
        body.locals.set(step.item, item);
        if (step.index !== undefined) body.locals.set(step.index, position);
        passiveStatSteps(ex, body, step.steps, `${path}/steps`, stats);
        if (step.collect !== undefined) collected.push(ex.value(body, step.collect, `${path}/collect`));
      }
      return step.collect === undefined ? undefined : Object.freeze(collected);
    }
    case 'call': {
      const { template, inner, base } = templateFrame(ex, frame, step, path);
      passiveStatSteps(ex, inner, template.steps, `${base}/steps`, stats);
      return templateResult(ex, template, inner, base);
    }
    default:
      if (PASSIVE_ONLY_STEPS.has(step.type)) return undefined;
      return ex.fail(frame, path, 'context', `${step.type} cannot run in a passive rule`);
  }
}

/**
 * Collects the passive operations (modifiers, grants and configuration) of active sources. Passive rules
 * never spend, roll or interact, so the staged state is discarded.
 */
export async function collectPassive(ctx: RuntimeContext, sources: readonly RuntimeSource[]):
  Promise<{ operations: Operation[]; diagnostics: RuntimeDiagnostic[] }> {
  const operations: Operation[] = [];
  const diagnostics: RuntimeDiagnostic[] = [];
  for (const source of sources)
    for (const rule of source.automation.rules) {
      if (rule.trigger.type !== 'passive') continue;
      const result = await runRule({ ...ctx, interactions: undefined }, source, rule.id);
      if (result.status === 'completed') operations.push(...result.operations);
      else if (result.status === 'failed') diagnostics.push(...result.diagnostics);
      else if (result.status === 'cancelled')
        diagnostics.push({ path: result.path, code: 'context', source: source.key, message: 'Passive rules cannot ask for input' });
    }
  return { operations, diagnostics };
}

/** Whether passive steps (including branches, loops and called templates) contain a stat step for `stats`. */
export function touchesStats(steps: readonly Step[], stats: ReadonlySet<string>, templates: ReadonlyMap<string, Template>,
  seen = new Set<string>()): boolean {
  return Array.isArray(steps) && steps.some(step => {
    if (typeof step !== 'object' || step === null) return false;
    if ((step.type === 'modify' || step.type === 'grant') && stats.has(step.stat)) return true;
    if (step.type === 'generatedWeapon') return touchesStats(step.steps ?? [], stats, templates, seen);
    if (step.type === 'call') {
      const template = templates.get(step.template);
      if (!template || seen.has(template.id)) return !template;
      seen.add(template.id);
      return touchesStats(template.steps, stats, templates, seen);
    }
    return nestedStepLists(step).some(nested => touchesStats(nested.steps, stats, templates, seen));
  });
}

/**
 * Synchronously collects the `modify` and source-lifetime `grant` operations for `stats` from the passive rules of
 * active sources, for derived sheet values. Rules without such a step are not evaluated, and other steps of the
 * same rule are skipped unevaluated, so a stat read inside an unrelated rule cannot form a dependency cycle.
 * The caller's state is read directly and never changed; failures are returned as diagnostics.
 */

export function collectPassiveStats(ctx: RuntimeContext, sources: readonly RuntimeSource[], stats: readonly string[]):
  { operations: Operation[]; diagnostics: RuntimeDiagnostic[] } {
  const operations: Operation[] = [];
  const diagnostics: RuntimeDiagnostic[] = [];
  const wanted = new Set(stats);
  const templates = new Map((ctx.templates ?? []).map(template => [template.id, template]));
  const passiveCtx = { ...ctx, interactions: undefined };
  for (const source of sources)
    source.automation.rules.forEach((rule, index) => {
      if (rule.trigger.type !== 'passive' || !touchesStats(rule.steps, wanted, templates)) return;
      const path = `/rules/${index}`;
      try {
        const exec = new Execution(passiveCtx, false);
        const frame = exec.frame(source, rule.trigger);
        frame.rule = rule.id;
        if (rule.condition !== undefined && !exec.boolean(frame, rule.condition, `${path}/condition`)) return;
        passiveStatSteps(exec, frame, rule.steps, `${path}/steps`, wanted);
        operations.push(...exec.operations);
      } catch (error) {
        diagnostics.push(diagnosticOf(error, source));
      }
    });
  return { operations, diagnostics };
}

/**
 * Whether a passive roll modifier applies to a roll. Like a v1 modifier's `roll` target, `action`, `reaction` and
 * `damage` match any tag of the roll, not only its kind: a roll opened with both the reaction and action tags (a
 * reaction button's first bonus) takes `action` modifiers in v1, so it does here. Other targets match as for options.
 */
export function passiveRollMatches(trigger: Trigger, roll: RollContextData, meta: RollMeta, holder: string, sourceKey: string): boolean {
  if (trigger.type !== 'roll') return false;
  const byTag = trigger.on === 'action' || trigger.on === 'reaction' || trigger.on === 'damage';
  return rollMatches(byTag ? { ...trigger, on: 'any' } : trigger, roll, meta, holder, sourceKey) && (!byTag || roll.tags.includes(trigger.on));
}

/** One passive roll modifier contribution of a source: its evaluated flat value and dice, and its breakdown label (`texts.applied`). */
export interface PassiveRollModifier { source: string; rule: string; label: string; value: number;
  dice?: { count: number; sides: number; bonus?: number; subtract?: true } }

/**
 * Synchronously collects the `rollModifier` contributions of the passive roll modifier rules of `sources` that
 * apply to a roll, in source and rule order. The caller's state is read directly and never changed. A rule whose
 * condition or values cannot be evaluated is returned as a diagnostic, never skipped.
 */
export function collectPassiveRollModifiers(ctx: RuntimeContext, sources: readonly RuntimeSource[], roll: RollContextData,
  meta: RollMeta): { modifiers: PassiveRollModifier[]; diagnostics: RuntimeDiagnostic[] } {
  const modifiers: PassiveRollModifier[] = [];
  const diagnostics: RuntimeDiagnostic[] = [];
  const passiveCtx = { ...ctx, interactions: undefined };
  for (const source of sources)
    source.automation.rules.forEach((rule, index) => {
      if (!isPassiveRollModifier(rule) || !passiveRollMatches(rule.trigger, roll, meta, ctx.actor, source.key)) return;
      const path = `/rules/${index}`;
      try {
        const exec = new Execution(passiveCtx, false);
        const scope = exec.at(exec.frame(source, rule.trigger), `${path}/trigger`, () => eventValue(rule.trigger, { roll }));
        const frame = exec.frame(source, rule.trigger, scope);
        frame.rule = rule.id;
        if (rule.condition !== undefined && !exec.boolean(frame, rule.condition, `${path}/condition`)) return;
        passiveRollSteps(exec, frame, rule.steps, `${path}/steps`);
        for (const operation of exec.operations)
          if (operation.type === 'rollModifier') {
            if (operation.value !== undefined && typeof operation.value !== 'number') {
              diagnostics.push({ path: `${path}/steps`, code: 'value', source: source.key,
                message: 'A roll modifier value must be a number' });
              continue;
            }
            modifiers.push({ source: source.key, rule: rule.id,
              label: formatText(ruleText(rule, 'applied'), { source: source.name, label: rule.label }), value: operation.value ?? 0,
              ...operation.dice && { dice: operation.dice as unknown as PassiveRollModifier['dice'] } });
          }
      } catch (error) {
        diagnostics.push(diagnosticOf(error, source));
      }
    });
  return { modifiers, diagnostics };
}
