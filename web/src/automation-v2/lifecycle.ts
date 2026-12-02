// Effect lifecycle (task G3a): runs the end conditions and `while` conditions of v2 effects held by a character sheet,
// and zeroes resources whose `while` condition is false. The Java host mirrors it in dmmt.online.automation.EffectLifecycle.
// Contract: docs/AUTOMATION_V2_SCHEMA.md, "Effect lifecycle (G3a)".

import type { CharacterSheet } from '../daggerheart/data';
import { isObject } from './diagnostics';
import { sheetContext, sheetSources, type SourceProblem } from './dispatch';
import { resolvePool, ruleCondition, type RuntimeContext, type RuntimeEvent, type RuntimeSource } from './runtime';
import type { BooleanValue, EffectEnd, EndEvent, Rule, Step } from './schema';

/** One lifecycle event of the holder, with the data of its documented event scope (`eventScope` in validate.ts). */
export interface LifecycleEvent {
  event: EndEvent;
  data: RuntimeEvent;
  /**
   * The source tags of the roll that produced the event. A tag `option:effect:<effect id>:<option>` (or the own-uses form
   * `option:effect:<effect id>:roll:<option>:<option>`) keeps the effect whose end condition names `<option>` in `unlessOption`.
   */
  rollTags?: readonly string[];
}

export interface EndedEffect { id: string; key: string; name: string }

export interface LifecycleResult {
  /** Effects the lifecycle removed from the sheet, in sheet order. */
  ended: EndedEffect[];
  /** Pool keys (the sheet's `resources` map) set to 0 because their resource's `while` is false. */
  zeroed: string[];
  /** Conditions that could not be evaluated. Their effect stays and their resource keeps its value. */
  problems: SourceProblem[];
}

/** A stored effect instance with v2 lifecycle data (v1 instances carry no `key`). */
interface StoredEffect {
  id: string;
  key?: unknown;
  name: string;
  ends?: unknown;
  while?: unknown;
  params?: unknown;
  endProgress?: unknown;
  dmManaged?: boolean;
}

const MAX_SETTLE_ROUNDS = 100;

function v2Effects(c: CharacterSheet): StoredEffect[] {
  return (c.effects as unknown as StoredEffect[]).filter(effect => isObject(effect) && typeof effect.key === 'string');
}

/** True when the sheet holds anything the lifecycle settles: a v2 effect with `while`, or a v2 resource with `while`. */
function settles(c: CharacterSheet, sources: readonly RuntimeSource[]): boolean {
  return v2Effects(c).some(effect => effect.while !== undefined) || sources.some(source => whileResources(source).length > 0);
}

/**
 * The source's declared shared-pool resources with a `while` condition: top-level `resource` steps of its unconditional
 * passive rules (the declarations, as the host's `SourceAutomation.V2.declarations()` reads them) that share a pool.
 */
function whileResources(source: RuntimeSource): Extract<Step, { type: 'resource' }>[] {
  return source.automation.rules.filter(rule => rule.trigger.type === 'passive' && rule.condition === undefined)
    .flatMap(rule => rule.steps.filter((step): step is Extract<Step, { type: 'resource' }> =>
      step.type === 'resource' && step.while !== undefined && step.pool !== undefined));
}

/** The runtime source an effect's conditions are evaluated in: its own v2 automation, or an empty one with its params. */
function effectSource(effect: StoredEffect, sources: readonly RuntimeSource[]): RuntimeSource {
  const key = `effect:${effect.id}`;
  const found = sources.find(source => source.key === key);
  if (found) return found;
  const params: Record<string, number | boolean | string> = {};
  if (isObject(effect.params))
    for (const [name, value] of Object.entries(effect.params))
      if (typeof value === 'number' && Number.isFinite(value) || typeof value === 'boolean' || typeof value === 'string') params[name] = value;
  return { key, kind: 'effect', id: effect.name, name: effect.name, category: 'classes', automation: { rules: [] },
    ...Object.keys(params).length && { params } };
}

function condition(ctx: RuntimeContext, source: RuntimeSource, trigger: Rule['trigger'], value: BooleanValue | undefined,
  event?: RuntimeEvent): { ok: true; value: boolean } | { ok: false; message: string } {
  const rule: Rule = { id: 'lifecycle', trigger, ...value !== undefined && { condition: value }, steps: [] };
  const result = ruleCondition(ctx, source, rule, event);
  return result.ok ? result : { ok: false, message: result.diagnostic.message };
}

/** Whether the roll that produced the event selected the effect's own option `option`. */
function preserved(effect: StoredEffect, option: string, tags: readonly string[]): boolean {
  const prefix = `option:effect:${effect.id}:`;
  return tags.includes(`${prefix}${option}`) || tags.includes(`${prefix}roll:${option}:${option}`);
}

function remove(c: CharacterSheet, effect: StoredEffect, ended: EndedEffect[]): void {
  const index = (c.effects as unknown[]).indexOf(effect);
  if (index < 0) return;
  c.effects.splice(index, 1);
  ended.push({ id: effect.id, key: effect.key as string, name: effect.name });
}

/**
 * Runs the holder's end conditions for one event: every v2 effect with an end condition on `event.event` (holder ends; `actor:
 * "source"` ends are task K's) whose `when` holds and whose `unlessOption` the producing roll did not select counts the event;
 * on its `count`-th counted event (default 1) the effect ends. Counts below `count` are kept on the effect instance as
 * `endProgress` (by end condition index). DM-managed effects never end here. The sheet is changed in place; callers save it
 * as they save the rest of the change that produced the event. Effects whose conditions cannot be evaluated stay and are
 * reported.
 */
export function endEffects(c: CharacterSheet, input: LifecycleEvent): LifecycleResult {
  const result: LifecycleResult = { ended: [], zeroed: [], problems: [] };
  const candidates = v2Effects(c).filter(effect => !effect.dmManaged && Array.isArray(effect.ends)
    && (effect.ends as EffectEnd[]).some(end => isObject(end) && end.event === input.event && (end.actor ?? 'holder') === 'holder'));
  if (!candidates.length) return result;
  const { sources } = sheetSources(c);
  const ctx = sheetContext(c, { sources });
  const tags = input.rollTags ?? [];
  for (const effect of candidates) {
    const source = effectSource(effect, sources);
    let ends = false;
    const progress: Record<string, number> = isObject(effect.endProgress) ? { ...effect.endProgress as Record<string, number> } : {};
    (effect.ends as EffectEnd[]).forEach((end, index) => {
      if (ends || end.event !== input.event || (end.actor ?? 'holder') !== 'holder') return;
      if (end.unlessOption !== undefined && preserved(effect, end.unlessOption, tags)) return;
      // An end without `when` holds for every such event; its data is read only by a condition (as on the host).
      const holds = end.when === undefined ? { ok: true as const, value: true }
        : condition(ctx, source, { type: 'event', event: end.event }, end.when, input.data);
      if (!holds.ok) {
        result.problems.push({ source: source.key, name: effect.name, message: `End condition ${index + 1}: ${holds.message}` });
        return;
      }
      if (!holds.value) return;
      const count = (typeof progress[index] === 'number' ? progress[index] : 0) + 1;
      if (count >= (end.count ?? 1)) ends = true;
      else progress[index] = count;
    });
    if (ends) remove(c, effect, result.ended);
    else if (Object.keys(progress).length) (effect as { endProgress?: unknown }).endProgress = progress;
  }
  return result;
}

/**
 * Settles state-based lifetimes after any change of the holder: an effect whose `while` is false ends (repeated until no
 * more end, since an ended effect can end another that requires it), then every pool shared by an active v2 source whose
 * resource declares a false `while` is set to 0. Changes the sheet in place.
 */
export function settleEffects(c: CharacterSheet): LifecycleResult {
  const result: LifecycleResult = { ended: [], zeroed: [], problems: [] };
  // Evaluating conditions derives the sheet's stats, which settles effects again (syncDerived); the outer call settles.
  if (settling.has(c)) return result;
  settling.add(c);
  try { return settle(c, result); } finally { settling.delete(c); }
}

const settling = new WeakSet<CharacterSheet>();

/** A cheap scan, before the sheet's sources are built: anything on the sheet that `settleEffects` could change. */
function mightSettle(c: CharacterSheet): boolean {
  if (v2Effects(c).some(effect => effect.while !== undefined)) return true;
  const visit = (value: unknown, depth: number): boolean => {
    if (depth > 64 || typeof value !== 'object' || value === null) return false;
    if (Array.isArray(value)) return value.some(item => visit(item, depth + 1));
    const record = value as Record<string, unknown>;
    if (record.type === 'resource' && record.while !== undefined) return true;
    return Object.values(record).some(item => visit(item, depth + 1));
  };
  const rows = [c.features, c.heritage, c.loadout, c.vault, c.activeWeapons, c.carriedWeapons, c.activeArmor, c.carriedArmor,
    c.inventory, c.effects];
  return rows.some(row => visit(row, 0));
}

function settle(c: CharacterSheet, result: LifecycleResult): LifecycleResult {
  if (!mightSettle(c)) return result;
  let { sources } = sheetSources(c);
  if (!settles(c, sources)) return result;
  for (let round = 0; round < MAX_SETTLE_ROUNDS; round++) {
    const ctx = sheetContext(c, { sources });
    const ending = v2Effects(c).filter(effect => !effect.dmManaged && effect.while !== undefined).filter(effect => {
      const source = effectSource(effect, sources);
      const holds = condition(ctx, source, { type: 'passive' }, effect.while as BooleanValue);
      if (holds.ok) return !holds.value;
      if (round === 0) result.problems.push({ source: source.key, name: effect.name, message: `While condition: ${holds.message}` });
      return false;
    });
    if (!ending.length) break;
    for (const effect of ending) remove(c, effect, result.ended);
    sources = sheetSources(c).sources;
  }
  const ctx = sheetContext(c, { sources });
  for (const source of sources) {
    if (source.inactive) continue;
    for (const resource of whileResources(source)) {
      const holds = condition(ctx, source, { type: 'passive' }, resource.while);
      if (!holds.ok) {
        result.problems.push({ source: source.key, name: source.name, message: `Resource "${resource.id}" while condition: ${holds.message}` });
        continue;
      }
      if (holds.value) continue;
      const { key } = resolvePool(sources, source, resource.pool!);
      c.resources ??= {};
      if (c.resources[key] !== 0) {
        c.resources[key] = 0;
        result.zeroed.push(key);
      }
    }
  }
  return result;
}
