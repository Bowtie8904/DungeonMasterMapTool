// Effect lifecycle (task G3a): runs the end conditions and `while` conditions of v2 effects held by a character sheet,
// and zeroes resources whose `while` condition is false. The Java host mirrors it in dmmt.online.automation.EffectLifecycle.
// Contract: docs/AUTOMATION_V2_SCHEMA.md, "Effect lifecycle (G3a)".

import type { CharacterSheet } from '../daggerheart/data';
import { isObject } from '../core/util/json';
import { sheetContext, sheetSources, type SourceProblem } from './dispatch';
import { literalTrackLine, poolDeclarations, resolvePool, ruleCondition, type RuntimeContext, type RuntimeEvent, type RuntimeSource } from './runtime';
import type { BooleanValue, EffectEnd, EndEvent, Rule, Step } from './schema';
import { isLiteralTrackChange } from './validate';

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
  /** Task G3h: the report lines of the `effect.expired` consequences of the ended effects, in order. */
  reports: string[];
}

/** A stored effect instance with v2 lifecycle data (v1 instances carry no `key`). */
interface StoredEffect {
  id: string;
  key?: unknown;
  name: string;
  kind?: unknown;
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

/** Ends an effect the lifecycle ended (`cause` "lifecycle"): its `effect.expired` consequences, then its removal. */
function remove(c: CharacterSheet, effect: StoredEffect, result: LifecycleResult, ctx: RuntimeContext, sources: readonly RuntimeSource[]): void {
  const index = (c.effects as unknown[]).indexOf(effect);
  if (index < 0) return;
  expire(c, effect, 'lifecycle', ctx, sources, result);
  c.effects.splice((c.effects as unknown[]).indexOf(effect), 1);
  result.ended.push({ id: effect.id, key: effect.key as string, name: effect.name });
}

const TRACK_FIELDS = { hp: 'hp', stress: 'stress', armor: 'armorTrack', hope: 'hope' } as const;

/**
 * Task G3h: the consequences of an expiring v2 effect: each `effect.expired` rule of its own automation whose condition holds (read
 * in the effect's scope, with `event.effect {key, kind, cause}`) applies its steps to the sheet in place, as the host's
 * `EffectLifecycle` does: a `change` of hp, stress or armor marks (`mark`, `clear`, `set`, capped by the slots), of Hope (`gain`,
 * `clear`, `set`, capped by the slots), or of a shared pool the effect declares or binds (`set`, `gain`, `clear`, `mark`; never
 * below 0), and a `report` adds its text to `result.reports`. The validator admits only these steps (`isExpiryConsequence`).
 */
function expire(c: CharacterSheet, effect: StoredEffect, cause: 'duration' | 'lifecycle', ctx: RuntimeContext,
  sources: readonly RuntimeSource[], result: LifecycleResult): void {
  const source = effectSource(effect, sources);
  for (const rule of source.automation.rules) {
    if (rule.trigger.type !== 'event' || rule.trigger.event !== 'effect.expired') continue;
    const data = { effect: { key: String(effect.key ?? effect.name), kind: String(effect.kind ?? ''), cause } };
    const holds = rule.condition === undefined ? { ok: true as const, value: true } : condition(ctx, source, rule.trigger, rule.condition, data);
    if (!holds.ok) {
      result.problems.push({ source: source.key, name: effect.name, message: `Expiry rule "${rule.id}": ${holds.message}` });
      continue;
    }
    if (!holds.value) continue;
    // Pools resolve first, so a rule that cannot apply changes nothing (as on the host).
    const declared = poolDeclarations(source.automation);
    const missing = rule.steps.find(step => step.type === 'change' && typeof (step.resource as { resource?: unknown }).resource === 'string'
      && ![...declared.shared, ...declared.bound].some(item => item.id === (step.resource as { resource: string }).resource));
    if (missing?.type === 'change') {
      result.problems.push({ source: source.key, name: effect.name,
        message: `Expiry rule "${rule.id}": "${(missing.resource as { resource: string }).resource}" is not a shared pool of the effect` });
      continue;
    }
    for (const step of rule.steps) {
      if (step.type === 'report') { result.reports.push(step.text.replace(/\{\{/g, '{').replace(/\}\}/g, '}')); continue; }
      if (step.type !== 'change' || (typeof step.amount !== 'number' && step.amount !== 'all')) continue;
      const ref = step.resource as { track?: keyof typeof TRACK_FIELDS; resource?: string };
      if (ref.track && ref.track in TRACK_FIELDS) {
        const track = c[TRACK_FIELDS[ref.track]] as { on: number; slots: number };
        const amount = step.amount === 'all' ? track.slots : step.amount;
        const raise = ref.track === 'hope' ? step.operation === 'gain' : step.operation === 'mark';
        track.on = step.operation === 'set' ? Math.max(0, Math.min(track.slots, amount))
          : raise ? Math.min(track.slots, track.on + amount) : Math.max(0, track.on - amount);
        continue;
      }
      const pool = [...declared.shared, ...declared.bound].find(item => item.id === ref.resource)!.pool;
      const { key } = resolvePool(sources, source, pool);
      const pools = (c.resources ??= {});
      const current = typeof pools[key] === 'number' ? pools[key] : 0;
      const amount = step.amount === 'all' ? current : step.amount;
      pools[key] = step.operation === 'set' ? Math.max(0, amount) : step.operation === 'gain' ? current + amount : Math.max(0, current - amount);
    }
  }
}

/**
 * Task G3h: the effects a rest ends by their duration (`until` among `expiring`): every v2 effect's `effect.expired` consequences
 * with cause "duration", before the rest removes it (v1's `applyRest` marked Wild Surge's Stress there). Changes the sheet in
 * place; the caller removes the effects. Returns the consequences' report lines.
 */
export function expireForRest(c: CharacterSheet, expiring: readonly string[], keep?: ReadonlySet<string>): string[] {
  const result: LifecycleResult = { ended: [], zeroed: [], problems: [], reports: [] };
  // Task RD1: `keep` names effects this rest created (a rest move's), which last until the next rest and do not expire now.
  const effects = v2Effects(c).filter(effect => !effect.dmManaged && !keep?.has(String((effect as { id?: unknown }).id)) && expiring.includes(String((effect as { until?: unknown }).until ?? 'manual')));
  if (!effects.length || !effects.some(effect => JSON.stringify((effect as { automation?: unknown }).automation ?? {}).includes('effect.expired')))
    return [];
  const { sources } = sheetSources(c);
  for (const effect of effects) expire(c, effect, 'duration', sheetContext(c, { sources }), sources, result);
  for (const problem of result.problems) console.warn(`${problem.name}: ${problem.message}`);
  return result.reports;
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
  const result: LifecycleResult = { ended: [], zeroed: [], problems: [], reports: [] };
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
    if (ends) remove(c, effect, result, ctx, sources);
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
  const result: LifecycleResult = { ended: [], zeroed: [], problems: [], reports: [] };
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

/**
 * Task G3h: a watch rule the host applies itself (`HostEffectLifecycle.afterChange`, `SourceAutomation.isHostWatch`): every step
 * is an `applyEffect` without `target`, effect `bindings` or an expression `lockedHp` (nothing is evaluated on the host), or a `removeEffect` of a key without `target` (task Z3: not `self`). The browser runs every other
 * watch rule (`watchRuns`), so no watch rule runs on both.
 */
export function isHostWatch(rule: Rule): boolean {
  return rule.trigger.type === 'watch' && rule.steps.length > 0 && rule.steps.every(step => step?.type === 'applyEffect'
    ? step.target === undefined && isObject(step.effect) && step.effect.bindings === undefined && !isObject(step.effect.lockedHp)
    : step?.type === 'removeEffect' ? step.target === undefined && step.self === undefined : isLiteralTrackChange(step));
}

export { isLiteralTrackChange };

/**
 * Task Z4: applies a literal track change (`isLiteralTrackChange`) to the holder's sheet in place, as the host's watch and
 * armor-cleared consequences do: marks of HP, Stress or Armor (`mark`, `clear`, `set`) and Hope (`gain`, `clear`, `set`), capped by
 * the track's slots and never below 0. Returns the amount changed and its report line ("<label>: gained 1 Hope.").
 */
export function applyLiteralTrackChange(c: CharacterSheet, step: Extract<Step, { type: 'change' }>, label: string): { amount: number; line: string } {
  const name = (step.resource as { track: keyof typeof TRACK_FIELDS }).track;
  const track = c[TRACK_FIELDS[name]] as { on: number; slots: number };
  const before = track.on;
  const amount = step.amount as number;
  const raise = name === 'hope' ? step.operation === 'gain' : step.operation === 'mark';
  track.on = step.operation === 'set' ? Math.max(0, Math.min(track.slots, amount))
    : raise ? Math.min(track.slots, track.on + amount) : Math.max(0, track.on - amount);
  return { amount: Math.abs(track.on - before), line: literalTrackLine(label, step, Math.abs(track.on - before)) };
}

/**
 * Task Z4: the equipped armor's `armor.cleared` rules for one Armor clear of the holder (v1 `overflowHope`, which every v1 Armor clear
 * applied: damage rewards, rest repair, actions). `requested` is the number of slots the clear asked for and `cleared` the number it
 * cleared. Each rule whose condition holds (read with `event.armor {requested, cleared}`) applies its literal track changes to the
 * sheet in place; the report line names the armor's feature, else the armor, as v1 named it. A rule whose condition cannot be
 * evaluated changes nothing and adds a line naming the problem. The v2 runtime (`Execution.change`) and the host
 * (`OnlineSessionServer.armorOverflowHope`) apply the same rules on their own Armor clears.
 */
export function armorCleared(c: CharacterSheet, requested: number, cleared: number): string[] {
  const armor = c.activeArmor as { name?: string; feature?: { name?: string }; automation?: unknown; instanceId?: unknown } | undefined;
  if (!armor || !isObject(armor.automation) || !JSON.stringify(armor.automation.rules ?? []).includes('"armor.cleared"')) return [];
  const { sources, problems } = sheetSources(c);
  const source = sources.find(item => item.kind === 'armor' && !item.inactive && item.key === armor.instanceId);
  if (!source) {
    // The armor holds Armor-clear rules that cannot run (invalid, unsynced or held by a stale state): say so, never drop them.
    const problem = problems.find(item => item.source === armor.instanceId || item.source === 'activeArmor');
    return [`${armor.feature?.name ?? armor.name ?? 'Armor'}: its Armor-clear rule did not run (${problem?.message ?? 'the armor is not a runnable v2 source'}).`];
  }
  const label = armor.feature?.name ?? armor.name ?? source.name;
  const ctx = sheetContext(c, { sources });
  const lines: string[] = [];
  for (const rule of source.automation.rules) {
    if (rule.trigger.type !== 'event' || rule.trigger.event !== 'armor.cleared') continue;
    const holds = condition(ctx, source, rule.trigger, rule.condition, { armor: { requested, cleared } });
    if (!holds.ok) { lines.push(`${label}: ${holds.message}`); continue; }
    if (!holds.value) continue;
    for (const step of rule.steps)
      if (step.type === 'change' && isLiteralTrackChange(step)) lines.push(applyLiteralTrackChange(c, step, label).line);
  }
  return lines;
}


const pendingReports = new WeakMap<CharacterSheet, string[]>();

/**
 * Task G3h: the report lines of consequences the browser's own settling applied (`syncEffectDependencies`), which have no
 * damage, rest or roll report to join: the sheet view takes them and posts them to the chat, as v1 posted Wild Surge's line.
 */
export function queueLifecycleReports(c: CharacterSheet, lines: readonly string[]): void {
  if (lines.length) pendingReports.set(c, [...pendingReports.get(c) ?? [], ...lines]);
}

/** Task G3h: takes (and clears) the queued settling report lines of the sheet. */
export function takeLifecycleReports(c: CharacterSheet): string[] {
  const lines = pendingReports.get(c) ?? [];
  pendingReports.delete(c);
  return lines;
}

const ROW_FIELDS = ['features', 'heritage', 'loadout', 'vault', 'activeWeapons', 'carriedWeapons', 'activeArmor', 'carriedArmor', 'inventory'] as const;

function rowsOf(c: CharacterSheet, field: typeof ROW_FIELDS[number]): Record<string, unknown>[] {
  const value = (c as unknown as Record<string, unknown>)[field];
  return (field === 'activeArmor' ? [value] : Array.isArray(value) ? value : []).filter(isObject) as Record<string, unknown>[];
}

/**
 * Task G3h: a cheap scan, before any source is built or validated: whether a row or effect of the sheet holds a watch rule the
 * browser runs (`isHostWatch` false).
 */
export function holdsBrowserWatch(c: CharacterSheet): boolean {
  const automations = [...ROW_FIELDS.flatMap(field => rowsOf(c, field)), ...(Array.isArray(c.effects) ? c.effects : [])]
    .map(row => (row as { automation?: unknown }).automation);
  return automations.some(automation => isObject(automation) && Array.isArray(automation.rules) && (automation.rules as unknown[])
    .some(rule => isObject(rule) && isObject(rule.trigger) && rule.trigger.type === 'watch' && Array.isArray(rule.steps) && !isHostWatch(rule as unknown as Rule)));
}

/**
 * Task G3h (`EffectLifecycle.withCurrentDefinitions`): a copy of `previous` whose rows (by `instanceId`) and effects (by `id`) that
 * `current` also holds carry the current automation object, so a watch condition compares both states under one definition.
 */
export function withCurrentDefinitions(previous: CharacterSheet, current: CharacterSheet): CharacterSheet {
  const rows = new Map<string, unknown>();
  for (const field of ROW_FIELDS)
    for (const row of rowsOf(current, field)) if (typeof row.instanceId === 'string') rows.set(row.instanceId, row.automation);
  const effects = new Map<string, unknown>((current.effects ?? []).map(effect => [effect.id, (effect as { automation?: unknown }).automation]));
  const copy = structuredClone(previous);
  const replace = (row: Record<string, unknown>, automation: unknown) => {
    if (automation === undefined) delete row.automation;
    else row.automation = automation;
  };
  // Task K5: a row the stored sheet holds without an `instanceId` (only the browser assigns them) is the same source as the
  // current row with an ID of the same catalog ID (or name), so it takes that ID and its definition and its state is read
  // rather than lost: otherwise the first save after an upgrade reads the source as absent before and every `enter` fires.
  const unmatched = new Map<string, Record<string, unknown>[]>();
  const identity = (row: Record<string, unknown>) => String((row.catalog as { id?: unknown } | undefined)?.id ?? row.name ?? '');
  const previousIds = new Set<string>();
  for (const field of ROW_FIELDS) for (const row of rowsOf(copy, field)) if (typeof row.instanceId === 'string') previousIds.add(row.instanceId);
  for (const field of ROW_FIELDS)
    for (const row of rowsOf(current, field))
      if (typeof row.instanceId === 'string' && !previousIds.has(row.instanceId)) {
        const key = identity(row);
        unmatched.set(key, [...unmatched.get(key) ?? [], row]);
      }
  for (const field of ROW_FIELDS)
    for (const row of rowsOf(copy, field)) {
      if (typeof row.instanceId === 'string') { if (rows.has(row.instanceId)) replace(row, rows.get(row.instanceId)); continue; }
      const match = unmatched.get(identity(row))?.shift();
      if (!match) continue;
      row.instanceId = match.instanceId;
      replace(row, match.automation);
    }
  for (const effect of copy.effects ?? []) if (effects.has(effect.id)) replace(effect as unknown as Record<string, unknown>, effects.get(effect.id));
  return copy;
}

/** A browser-run watch rule whose edge a sheet change crossed: the source as it is now (or was, when it left the sheet). */
export interface WatchRun { source: RuntimeSource; rule: Rule }

/**
 * Task G3h, the browser's watch rule producer: the watch rules that are not host-applied (`isHostWatch`) whose condition crossed
 * their edge between the sheet as it was (`before`) and as it is (`after`), in sheet and rule order (sources of `after`, then
 * sources only `before` held), with the same edge rule as the host (`watchTransitions`; a source absent from a state reads its
 * condition as false there). Conditions that cannot be evaluated keep their rule from running and are reported. The caller runs
 * each rule on the current sheet and commits it through the G1 batch (`v2WatchRules` in v2-sheet.ts).
 */
export function watchRuns(before: CharacterSheet, after: CharacterSheet): { runs: WatchRun[]; problems: SourceProblem[] } {
  if (!holdsBrowserWatch(before) && !holdsBrowserWatch(after)) return { runs: [], problems: [] };
  // Only the watched state crosses an edge: `before` is read with the current definitions of the sources both states hold, so
  // a catalog refresh that switches a source between v1 and v2 is no edge (and unchanged sources reuse their validation).
  before = withCurrentDefinitions(before, after);
  const browserWatches = (c: CharacterSheet) => {
    const { sources } = sheetSources(c);
    return { ctx: sheetContext(c, { sources }), sources: sources.filter(source => source.automation.rules.some(rule =>
      rule.trigger.type === 'watch' && !isHostWatch(rule))) };
  };
  const was = browserWatches(before);
  const now = browserWatches(after);
  const runs: WatchRun[] = [];
  const problems: SourceProblem[] = [];
  const keys = [...new Set([...now.sources, ...was.sources].map(source => source.key))];
  for (const key of keys) {
    const current = now.sources.find(source => source.key === key);
    const previous = was.sources.find(source => source.key === key);
    const source = (current ?? previous)!;
    for (const rule of source.automation.rules) {
      if (rule.trigger.type !== 'watch' || isHostWatch(rule)) continue;
      const state = (side: { ctx: RuntimeContext } , holder: RuntimeSource | undefined) => {
        const owned = holder?.automation.rules.find(item => item.id === rule.id && item.trigger.type === 'watch');
        return holder && owned ? ruleCondition(side.ctx, holder, owned) : { ok: true as const, value: false };
      };
      const a = state(was, previous);
      const b = state(now, current);
      if (!a.ok || !b.ok) {
        for (const result of [a, b]) if (!result.ok) problems.push({ source: key, name: source.name, message: `Watch rule "${rule.id}": ${result.diagnostic.message}` });
        continue;
      }
      if (!(rule.trigger.edge === 'enter' ? !a.value && b.value : a.value && !b.value)) continue;
      // Task K9: `given` must hold on both states (a source absent from one fails it).
      if (rule.trigger.given !== undefined) {
        const holds = (side: { ctx: RuntimeContext }, holder: RuntimeSource | undefined) => {
          const owned = holder?.automation.rules.find(item => item.id === rule.id && item.trigger.type === 'watch');
          return holder && owned?.trigger.type === 'watch' && owned.trigger.given !== undefined
            ? condition(side.ctx, holder, { type: 'passive' }, owned.trigger.given) : { ok: true as const, value: false };
        };
        const g = [holds(was, previous), holds(now, current)];
        const failed = g.find(result => !result.ok);
        if (failed && !failed.ok) { problems.push({ source: key, name: source.name, message: `Watch rule "${rule.id}": ${failed.message}` }); continue; }
        if (!g.every(result => result.ok && result.value)) continue;
      }
      runs.push({ source, rule });
    }
  }
  return { runs, problems };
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
    for (const effect of ending) remove(c, effect, result, ctx, sources);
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
