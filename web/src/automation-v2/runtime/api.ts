// Entry points callers use: run a rule, evaluate a condition or a declaration of a rule, list available actions and watch
// transitions, and the read-only pool and summon queries the sheet uses.

import { formatText } from '../../core/util/text-template';
import { sharedText } from './daggerheart';
import { evaluateToJson, EvaluationError, toJson, type JsonValue, type RuntimeValue } from '../evaluate';
import type { NumberValue, Reset, Rule, Step, Trigger, Value } from '../schema';
import { stepText } from '../required-texts';
import { type RuntimeSource, type SummonRequest, type RuntimeContext, type RuntimeDiagnostic, type RuntimeResult, type RuntimeEvent, RuntimeFailure, Cancelled, declarationsOf, counterOverride, type Frame } from './context';
import { eventValue } from './events';
import { Execution } from './execution';
import { poolDeclarations, type PoolDefinition, resolvePool, poolDefinitionByKey, type GroupMember, groupMembers } from './pools';
import { choiceOptions } from './steps/choices';
import { collectItems } from './steps/control';
import { entityPools } from './steps/entities';
import { reportText } from './steps/report';

export function diagnosticOf(error: unknown, source: RuntimeSource | undefined): RuntimeDiagnostic {
  if (error instanceof RuntimeFailure)
    return { path: error.path, code: error.code, message: error.detail, ...source && { source: source.key },
      ...error.calls.length && { calls: [...error.calls] }, ...error.amount !== undefined && { amount: error.amount } };
  if (error instanceof EvaluationError) return { path: '', code: error.code, message: error.message, ...source && { source: source.key } };
  throw error;
}

export function findRule(source: RuntimeSource, ruleId: string): { rule: Rule; path: string } | undefined {
  const index = source.automation.rules.findIndex(rule => rule.id === ruleId);
  return index < 0 ? undefined : { rule: source.automation.rules[index], path: `/rules/${index}` };
}

/**
 * Runs one rule in a staged transaction. Checks the event data and condition, then executes the steps in order.
 * Only a completed run returns state; skipped, cancelled and failed runs leave nothing to commit.
 */
export async function runRule(ctx: RuntimeContext, source: RuntimeSource, ruleId: string,
  event?: RuntimeEvent): Promise<RuntimeResult> {
  try {
    const found = findRule(source, ruleId);
    if (!found) return { status: 'failed', diagnostics: [{ path: '/rules', code: 'reference', source: source.key,
      message: `"${source.name}" has no rule "${ruleId}"` }] };
    const { rule, path } = found;
    const exec = new Execution(ctx);
    const initial = exec.frame(source, rule.trigger);
    const scope = exec.at(initial, `${path}/trigger`, () => eventValue(rule.trigger, event));
    const frame = exec.frame(source, rule.trigger, scope);
    frame.rule = rule.id;
    if (rule.condition !== undefined && !exec.boolean(frame, rule.condition, `${path}/condition`))
      return { status: 'skipped', reason: 'The rule condition is false' };
    // v1 blocks every action of an inventory row with none left ("None left"); the host keeps no quantity-0 consumable either.
    if (rule.trigger.type === 'action' && source.inventory === true && exec.staged.quantities[source.key] === 0)
      return { status: 'failed', diagnostics: [{ path: `${path}/trigger`, code: 'unavailable', source: source.key, message: sharedText('blocked.noneLeft') }] };
    await exec.steps(frame, rule.steps, `${path}/steps`);
    const segments = exec.runSegments(source.key);
    // A claim limit from the run, a whole number from 0 (no claim) to 100.
    let inviteMaxClaims: number | undefined;
    if (rule.invite !== undefined && typeof rule.invite.maxClaims === 'object') {
      const at = `${path}/invite/maxClaims`;
      inviteMaxClaims = exec.number(frame, rule.invite.maxClaims, at);
      if (!Number.isInteger(inviteMaxClaims) || inviteMaxClaims < 0 || inviteMaxClaims > 100)
        exec.fail(frame, at, 'value', `The claim limit must be a whole number from 0 to 100, not ${inviteMaxClaims}`);
    }
    return { status: 'completed', state: exec.staged, operations: exec.operations, reports: exec.reports,
      results: Object.fromEntries([...frame.results].map(([key, value]) => [key, toJson(value)])), ...segments && { segments },
      ...inviteMaxClaims !== undefined && { inviteMaxClaims } };
  } catch (error) {
    if (error instanceof Cancelled) return { status: 'cancelled', path: error.path };
    return { status: 'failed', diagnostics: [diagnosticOf(error, source)] };
  }
}

/** Evaluates a rule's condition without running it. Missing conditions are true. */
export function ruleCondition(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, event?: RuntimeEvent):
  { ok: true; value: boolean } | { ok: false; diagnostic: RuntimeDiagnostic } {
  try {
    const exec = new Execution(ctx);
    const index = source.automation.rules.indexOf(rule);
    const path = index < 0 ? '' : `/rules/${index}`;
    const scope = exec.at(exec.frame(source, rule.trigger), `${path}/trigger`, () => eventValue(rule.trigger, event));
    const frame = exec.frame(source, rule.trigger, scope);
    const condition = rule.trigger.type === 'watch' ? rule.trigger.condition : rule.condition;
    const at = rule.trigger.type === 'watch' ? `${path}/trigger/condition` : `${path}/condition`;
    return { ok: true, value: condition === undefined ? true : exec.boolean(frame, condition, at) };
  } catch (error) {
    return { ok: false, diagnostic: diagnosticOf(error, source) };
  }
}

/**
 * Synchronously evaluates one value of a rule (`value` at JSON Pointer `path` inside the source automation) in its
 * source's scope with the rule's event data, for code-owned pipelines that read a rule's steps as declarations (the damage
 * resolution reads `damage.before` rules this way). The caller's state is read directly and never changed.
 */
export function ruleValue(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, value: Value, path: string,
  type: 'number' | 'boolean' | 'string', event?: RuntimeEvent, results?: Readonly<Record<string, RuntimeValue>>):
  { ok: true; value: number | boolean | string } | { ok: false; diagnostic: RuntimeDiagnostic } {
  return ruleDeclaration(ctx, source, rule, event, results, (exec, frame) =>
    type === 'number' ? exec.number(frame, value as NumberValue, path)
      : type === 'string' ? exec.value(frame, value, path, 'string') as string : exec.boolean(frame, value, path));
}

/**
 * Public expression-evaluation API: evaluates a v2 value (a literal, an `{expr}` or a record of them) in the scope of `source` on
 * the sheet `ctx` describes, as a step of that source would, and returns it as JSON (handles are tagged identities). Synchronous and
 * read-only: nothing is staged or committed and no interaction runs. `trigger` and `event` give the scope of a rule (default: an
 * `action` trigger without event); `lets` are earlier `let` steps whose results the value may read. A value that cannot be
 * evaluated now returns the diagnostic.
 */
export function evaluateExpression(ctx: RuntimeContext, source: RuntimeSource, value: Value,
  options: { trigger?: Trigger; event?: RuntimeEvent; lets?: readonly Step[] } = {}):
  { ok: true; value: JsonValue } | { ok: false; diagnostic: RuntimeDiagnostic } {
  const rule: Rule = { id: '__evaluate', trigger: options.trigger ?? { type: 'action' }, steps: [] };
  return ruleDeclaration(ctx, source, rule, options.trigger ? options.event : undefined, undefined, (exec, frame) => {
    for (const [index, step] of (options.lets ?? []).entries())
      if (step.type === 'let') frame.results.set(step.as, exec.value(frame, step.value, `/lets/${index}/value`));
    return evaluateToJson(value, exec.env(frame));
  });
}

/**
 * For the same declaration readers, a rule's effect `bindings` (as JSON, as `applyEffect` stores them as the effect's
 * params) or a report text formatted from its values exactly as the `report` step formats it. `results` are the values earlier
 * declarations bound (`as`).
 */
export function ruleBindings(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, bindings: Readonly<Record<string, Value>>,
  path: string, event?: RuntimeEvent, results?: Readonly<Record<string, RuntimeValue>>):
  { ok: true; value: Record<string, JsonValue> } | { ok: false; diagnostic: RuntimeDiagnostic } {
  return ruleDeclaration(ctx, source, rule, event, results, (exec, frame) => Object.fromEntries(Object.entries(bindings)
    .map(([key, value]) => [key, toJson(exec.value(frame, value, `${path}/${key}`))])));
}

/**
 * For the rest dialog's downtime moves, the options and bounds of a rule's `choose` step as it would ask them now (with the
 * results of the earlier steps), and, given an `answer`, the checked selection it binds (`selection`). `checkAvailable: false`
 * lists fewer options than the step's minimum instead of failing (the rest reports the unanswerable question).
 */
export function ruleChoice(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, step: Extract<Step, { type: 'choose' }>, path: string,
  event?: RuntimeEvent, results?: Readonly<Record<string, RuntimeValue>>, answer?: unknown, checkAvailable = true):
  { ok: true; value: { options: { id: string; label: string }[]; min: number; max: number; selection?: readonly string[] } }
  | { ok: false; diagnostic: RuntimeDiagnostic } {
  return ruleDeclaration(ctx, source, rule, event, results, (exec, frame) => {
    const choice = choiceOptions(exec, frame, step, path, checkAvailable);
    if (answer === undefined) return choice;
    return { ...choice, selection: Object.freeze(choice.max === 0 ? [] : exec.checkSelection(frame, answer, choice.options.map(option => option.id),
      choice.min, choice.max, path)) };
  });
}

/** The values a collect-only `forEach` produces (see `Execution.collectItems`), for the damage resolution. */
export function ruleCollect(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, step: Extract<Step, { type: 'forEach' }>,
  path: string, event?: RuntimeEvent, results?: Readonly<Record<string, RuntimeValue>>):
  { ok: true; value: readonly RuntimeValue[] } | { ok: false; diagnostic: RuntimeDiagnostic } {
  return ruleDeclaration(ctx, source, rule, event, results, (exec, frame) => collectItems(exec, frame, step, path));
}

export function ruleReport(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, step: Extract<Step, { type: 'report' }>,
  path: string, event?: RuntimeEvent, results?: Readonly<Record<string, RuntimeValue>>):
  { ok: true; value: string } | { ok: false; diagnostic: RuntimeDiagnostic } {
  return ruleDeclaration(ctx, source, rule, event, results, (exec, frame) => reportText(exec, frame, step, path));
}

export function ruleDeclaration<T>(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, event: RuntimeEvent | undefined,
  results: Readonly<Record<string, RuntimeValue>> | undefined, read: (exec: Execution, frame: Frame) => T):
  { ok: true; value: T } | { ok: false; diagnostic: RuntimeDiagnostic } {
  try {
    const exec = new Execution({ ...ctx, interactions: undefined }, false);
    const index = source.automation.rules.indexOf(rule);
    const base = index < 0 ? '' : `/rules/${index}`;
    const scope = exec.at(exec.frame(source, rule.trigger), `${base}/trigger`, () => eventValue(rule.trigger, event));
    const frame = exec.frame(source, rule.trigger, scope);
    frame.rule = rule.id;
    for (const [name, value] of Object.entries(results ?? {})) frame.results.set(name, value);
    return { ok: true, value: read(exec, frame) };
  } catch (error) {
    return { ok: false, diagnostic: diagnosticOf(error, source) };
  }
}

/**
 * A declared counter's maximum (raised by `counterMax`, as the `use` step reads it), its spent uses and its reset
 * period, synchronously, from the caller's state.
 */
export function counterUses(ctx: RuntimeContext, source: RuntimeSource, counter: string):
  { ok: true; max: number; used: number; per: Reset } | { ok: false; diagnostic: RuntimeDiagnostic } {
  try {
    const declaration = declarationsOf(source.automation).counters.get(counter);
    if (!declaration) throw new RuntimeFailure('', 'reference', `Undeclared counter "${counter}"`, []);
    const exec = new Execution({ ...ctx, interactions: undefined }, false);
    const max = Math.max(exec.integer(exec.frame(source), declaration.step.max, `${declaration.path}/max`, 0),
      counterOverride(ctx, source, counter));
    return { ok: true, max, used: ctx.state.sources[source.key]?.counters?.[counter]?.used ?? 0, per: declaration.step.per };
  } catch (error) {
    return { ok: false, diagnostic: diagnosticOf(error, source) };
  }
}

/** Action rules whose condition currently holds; condition failures are reported, not hidden. */
export function availableActions(ctx: RuntimeContext, source: RuntimeSource):
  { rules: Rule[]; diagnostics: RuntimeDiagnostic[] } {
  const rules: Rule[] = [];
  const diagnostics: RuntimeDiagnostic[] = [];
  for (const rule of source.automation.rules) {
    if (rule.trigger.type !== 'action') continue;
    const result = ruleCondition(ctx, source, rule);
    if (!result.ok) diagnostics.push(result.diagnostic);
    else if (result.value) rules.push(rule);
  }
  return { rules, diagnostics };
}

/** Watch rules whose condition crossed their edge between two states (`enter`: false→true, `exit`: true→false). */
export function watchTransitions(before: RuntimeContext, after: RuntimeContext, source: RuntimeSource):
  { rules: Rule[]; diagnostics: RuntimeDiagnostic[] } {
  const rules: Rule[] = [];
  const diagnostics: RuntimeDiagnostic[] = [];
  for (const rule of source.automation.rules) {
    if (rule.trigger.type !== 'watch') continue;
    const was = ruleCondition(before, source, rule);
    const now = ruleCondition(after, source, rule);
    if (!was.ok || !now.ok) { diagnostics.push(...[was, now].flatMap(result => result.ok ? [] : [result.diagnostic])); continue; }
    if (rule.trigger.edge === 'enter' ? !was.value && now.value : was.value && !now.value) rules.push(rule);
  }
  return { rules, diagnostics };
}

/**
 * The value every resource-map key that an active source defines should hold, where it differs from `ctx.state.pools`: an
 * absent pool becomes its definition's initial value, each value is clamped to 0 and its maximum, then, in resource order
 * (`groupMembers`), to the room its group has left under its own `groupMax`, counting only members that declare a
 * `groupMax`. A value that cannot be evaluated maps to its failure message and leaves the stored value as it is. Used to
 * store and re-clamp the values of the sheet's resources map (`materializeSharedPools`).
 */
export function sharedPoolInitials(ctx: RuntimeContext): Map<string, number | string> {
  const sources = Object.values(ctx.sources ?? {});
  const exec = new Execution({ ...ctx, interactions: undefined }, false);
  const out = new Map<string, number | string>();
  const entries: { key: string; member: GroupMember; value: number; groupMax?: number }[] = [];
  for (const [key, member] of groupMembers(sources)) {
    try {
      const stored = ctx.state.pools?.[key];
      const { source, resource } = member.definition;
      const max = exec.resourceMax(source, resource);
      const value = Math.max(0, Math.min(max ?? Infinity, stored ?? exec.initialValue(source, resource)));
      const step = declarationsOf(source.automation).resources.get(resource)!.step;
      entries.push({ key, member, value, ...step.group !== undefined && step.groupMax !== undefined && { groupMax: exec.groupMax(source, resource) } });
    } catch (error) {
      if (!(error instanceof RuntimeFailure) && !(error instanceof EvaluationError)) throw error;
      out.set(key, error.message);
    }
  }
  const used = new Map<string, number>();
  for (const entry of entries.sort((a, b) => a.member.rank - b.member.rank)) {
    if (entry.groupMax !== undefined && entry.member.group !== undefined) {
      const before = used.get(entry.member.group) ?? 0;
      entry.value = Math.max(0, Math.min(entry.value, entry.groupMax - before));
      used.set(entry.member.group, before + entry.value);
    }
    if (ctx.state.pools?.[entry.key] !== entry.value) out.set(entry.key, entry.value);
  }
  return out;
}

/** New values of declared resources after a period reset: shared pools by resources-map key, local resources by source key. */
export interface PeriodResourceResets { pools: Map<string, number>; resources: Map<string, Map<string, number>> }

/**
 * The values v2 `resource` declarations take at a reset event, by v1's rest rules (`applyRest`). With `longRestLoss`, every
 * active source's resource with a `loss` loses it; v1 applies it before the rest ends any
 * effect, so `applyRest` calls this once for the losses (no periods) and again after the effects ended for the resets. Every
 * resource whose `reset.per` is in `periods` is set to its `reset.to`, else its initial value, at least 0 (v1
 * `max(minimumReset ?? 0, resetValue ?? initial)`): a pool unclamped, as v1, a local resource clamped to its maximum. Local
 * resources of every source are reset; a shared pool is reset once per key by
 * its defining active source, else by the last inactive source sharing it. A value that cannot be evaluated is left
 * unchanged. Only the context's sources are considered.
 */
export function periodResourceResets(ctx: RuntimeContext, periods: ReadonlySet<Reset>, longRest: boolean): PeriodResourceResets {
  const exec = new Execution({ ...ctx, interactions: undefined }, false);
  const sources = Object.values(ctx.sources ?? {});
  const out: PeriodResourceResets = { pools: new Map(), resources: new Map() };
  const evaluated = (work: () => void) => {
    try { work(); }
    catch (error) { if (!(error instanceof RuntimeFailure) && !(error instanceof EvaluationError)) throw error; }
  };
  const setLocal = (source: RuntimeSource, id: string, value: number) => {
    let map = out.resources.get(source.key);
    if (!map) out.resources.set(source.key, map = new Map());
    map.set(id, value);
  };
  const local = (source: RuntimeSource, id: string) => out.resources.get(source.key)?.get(id) ?? exec.resourceValue(source, id);
  const pool = (key: string, definition: PoolDefinition) => out.pools.get(key)
    ?? ctx.state.pools?.[key] ?? exec.initialValue(definition.source, definition.resource);
  // Each pool key with the source and resource whose declaration rules it.
  const pools = new Map<string, PoolDefinition>();
  sources.forEach(source => {
    for (const { id, pool: shared } of poolDeclarations(source.automation).shared) {
      const key = resolvePool(sources, source, shared).key;
      pools.set(key, poolDefinitionByKey(sources, key) ?? { source, resource: id });
    }
  });
  if (longRest) {
    for (const source of sources) {
      if (source.inactive) continue;
      for (const [id, { step }] of declarationsOf(source.automation).resources)
        if (step.loss !== undefined && step.pool === undefined) evaluated(() => {
          const loss = exec.resourceNumber(source, id, 'loss', step.loss!);
          setLocal(source, id, Math.max(0, local(source, id) - loss));
        });
    }
    for (const [key, definition] of pools) {
      if (definition.source.inactive) continue;
      const step = declarationsOf(definition.source.automation).resources.get(definition.resource)!.step;
      if (step.loss !== undefined) evaluated(() => {
        out.pools.set(key, Math.max(0, pool(key, definition) - exec.resourceNumber(definition.source, definition.resource, 'loss', step.loss!)));
      });
    }
  }
  // v1 writes max(minimumReset ?? 0, resetValue ?? initial) unclamped; its syncResources (and v2's materializeSharedPools for a
  // pool) clamp it to the maximum and group room afterwards. The converter writes minimumReset and resetValue into `reset.to`,
  // so the value is `reset.to` or the initial value, at least 0.
  const resetValue = (source: RuntimeSource, id: string, step: Extract<Step, { type: 'resource' }>) => step.reset!.to === undefined
    ? exec.unclampedInitial(source, id) : Math.max(0, exec.resourceNumber(source, id, 'reset/to', step.reset!.to));
  for (const source of sources)
    for (const [id, { step }] of declarationsOf(source.automation).resources)
      if (step.pool === undefined && step.reset && periods.has(step.reset.per))
        evaluated(() => {
          // Nothing re-clamps a local resource after the rest, so it is clamped to its maximum here.
          const max = exec.resourceMax(source, id);
          const value = resetValue(source, id, step);
          setLocal(source, id, max === undefined ? value : Math.min(value, max));
        });
  for (const [key, definition] of pools) {
    const step = declarationsOf(definition.source.automation).resources.get(definition.resource)!.step;
    if (step.reset && periods.has(step.reset.per))
      evaluated(() => out.pools.set(key, resetValue(definition.source, definition.resource, step)));
  }
  return out;
}

/**
 * Why a `summonEntities` step of `source` cannot run now: the
 * group of the entity pools is full, or no pool has room. Undefined when it can; a limit that cannot be read gives its message.
 */
export function summonUnavailable(ctx: RuntimeContext, source: RuntimeSource, step: Extract<Step, { type: 'summonEntities' }>): string | undefined {
  try {
    const { pools, room } = entityPools(new Execution({ ...ctx, interactions: undefined }, false), source);
    if (room !== null && room <= 0 || !pools.some(pool => pool.space > 0))
      return formatText(stepText(step, 'unavailable'), { source: source.name });
    return undefined;
  } catch (error) {
    if (error instanceof RuntimeFailure) return error.detail;
    if (error instanceof EvaluationError) return error.message;
    throw error;
  }
}

/** The entity pools a summon of `source` would offer now (`SummonRequest.pools`), for display and tests. */
export function summonPools(ctx: RuntimeContext, source: RuntimeSource): Omit<SummonRequest, 'prompt' | 'perAction'> {
  const { pools, ...limits } = entityPools(new Execution({ ...ctx, interactions: undefined }, false), source);
  return { pools: pools.map(({ id, name, label, held, space }) => ({ id, name, label, held, space })), ...limits };
}

/**
 * The highest value a declared resource may hold now: the runtime's own capacity rule, so
 * the sheet's resource inputs and manual adjustment use the computation every change step uses. Undefined is uncapped.
 * Throws an `EvaluationError` or runtime failure when a limit cannot be evaluated.
 */
export function resourceCapacity(ctx: RuntimeContext, source: RuntimeSource, id: string): number | undefined {
  return new Execution({ ...ctx, interactions: undefined }, false).roomOf(source, id);
}
