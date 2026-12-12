// Step handlers that read and change resources, counters, state and inventory: setState, spend, change, changeFear, use,
// consumeItem, refreshUses and restoreUse.

import { MAX_STATE_STRING, type StateValue } from '../../state';
import { engineText, trackNoun } from '../../text-source';
import { ActorRef, describe, ResourceHandle, optionalGold, optionalTrack, toJson, type ActorSnapshot, type JsonValue, type RuntimeValue } from '../../evaluate';
import { CURRENT_TRACKS, REFRESH_PERIODS, UNSPENDABLE_TRACKS, type NumberValue, type ResourceRef, type SpentUse, type Step } from '../../schema';
import { isLiteralTrackChange } from '../../validate';
import { type RuntimeSource, RuntimeFailure, counterOverride, type Frame, storable } from '../context';
import { eventValue } from '../events';
import type { Execution } from '../execution';

/**
 * The report line of a literal track change of an `armor.cleared` rule (`isLiteralTrackChange`), naming the source's
 * label ("<feature>: gained <n> Hope."). Texts.json `report.literal.*`, shared with the host
 * (ArmorFeatureRules.literalTrackLine).
 */
export function literalTrackLine(label: string, step: Extract<Step, { type: 'change' }>, amount: number): string {
  const name = (step.resource as { track: string }).track;
  if (step.operation === 'set') return engineText('report.literal.set', { label, resource: trackNoun(name, step.amount as number), amount: step.amount as number });
  return engineText(`report.literal.${step.operation === 'gain' ? 'gain' : step.operation === 'mark' ? 'mark' : 'clear'}`,
    { label, amount, resource: trackNoun(name, amount) });
}

export function resourceHandle(ex: Execution, frame: Frame, ref: ResourceRef, path: string, target?: RuntimeValue): ResourceHandle {
  if (target !== undefined) {
    if (!(target instanceof ActorRef)) ex.fail(frame, path, 'type', `Expected an actor target, got ${describe(target)}`);
    if (!('track' in ref)) ex.fail(frame, path, 'resource', 'Cross-actor changes require an explicit core track');
    return new ResourceHandle(target.id, { track: ref.track });
  }
  if ('track' in ref) return new ResourceHandle(ex.ctx.actor, { track: ref.track });
  if ('resource' in ref) return ex.at(frame, path, () => ex.env(frame).resource(ref.resource));
  return ex.value(frame, ref, path, 'resource') as ResourceHandle;
}

/** Reads a handle as `{current, max}` where `current` counts what the pool holds (marks for HP/Stress/Armor). */
export function readPool(ex: Execution, frame: Frame, handle: ResourceHandle, path: string): { current: number; max?: number; marks: boolean; source?: RuntimeSource } {
  const target = handle.target;
  if ('track' in target) {
    const actor = ex.actorSnapshot(frame, handle.actor, path);
    if (actor.sheetless) ex.fail(frame, path, 'reference', `${actor.name} has no character sheet`);
    if (target.track === 'hope') return { current: actor.tracks.hope.current, max: actor.tracks.hope.max, marks: false };
    // Gold holds coins and has no maximum.
    if (target.track === 'gold') return { current: ex.at(frame, path, () => optionalGold(actor)).current, marks: false };
    const name = target.track;
    // The companion's Stress exists only while the character has a companion.
    const track = name === 'scars' || name === 'permanentHp' || name === 'companionStress'
      ? ex.at(frame, path, () => optionalTrack(actor, name)) : actor.tracks[name];
    return { current: track.marked, max: track.max, marks: true };
  }
  if (handle.actor !== ex.ctx.actor)
    ex.fail(frame, path, 'resource', 'Source-local resources of another actor cannot be changed by this workflow');
  if ('pool' in target) return { ...ex.at(frame, path, () => ex.poolByKey(target.pool, frame.source)), marks: false };
  const source = ex.sourceOf(frame, target.source, path);
  return ex.at(frame, path, () => ({ current: ex.resourceValue(source, target.resource),
    max: ex.capacity(source, target.resource), marks: false, source }));
}

export function writePool(ex: Execution, frame: Frame, handle: ResourceHandle, path: string, value: number, source?: RuntimeSource): void {
  const target = handle.target;
  if (ex.readOnly.has(handle))
    ex.fail(frame, path, 'resource', `The pool binding for "${handle.id}" is read-only; bind it with access "write" to spend or change it`);
  if ('track' in target) {
    const actor = ex.staged.actors[handle.actor];
    const tracks = actor.tracks;
    if (target.track === 'hope') tracks.hope.current = value;
    else if (target.track === 'gold') optionalGold(actor).current = value;
    else if (target.track === 'scars') {
      // Each scar crosses out one Hope slot: the Hope maximum shrinks and Hope above it is lost.
      const scars = optionalTrack(actor, 'scars');
      scars.marked = value;
      tracks.hope.max = Math.max(0, scars.max - value);
      tracks.hope.current = Math.min(tracks.hope.current, tracks.hope.max);
    } else if (target.track === 'permanentHp') {
      // Permanently marking HP also marks that many HP, never beyond the HP slots.
      const permanent = optionalTrack(actor, 'permanentHp');
      tracks.hp.marked = Math.min(tracks.hp.max, tracks.hp.marked + Math.max(0, value - permanent.marked));
      permanent.marked = value;
    } else if (target.track === 'companionStress') optionalTrack(actor, 'companionStress').marked = value;
    else tracks[target.track].marked = value;
  } else if ('pool' in target) (ex.staged.pools ??= {})[target.pool] = value;
  else ex.writeSlot(source!, frame, path, 'resources', target.resource, value);
}

export function wholeAmount(ex: Execution, frame: Frame, value: NumberValue, path: string): number {
  return ex.integer(frame, value, path, 0);
}

export async function setStateStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'setState' }>, path: string): Promise<undefined> {
  const declaration = frame.declared?.states.get(step.state);
  if (!declaration) return ex.fail(frame, `${path}/state`, 'reference', `Undeclared state "${step.state}"`);
  if (step.clear) {
    // Clearing an optional state removes its saved value.
    if (declaration.step.optional !== true) return ex.fail(frame, `${path}/clear`, 'state', 'Only an optional state can be cleared');
    const record = ex.sourceRecord(frame.source, frame, path);
    if (record.state) delete record.state[step.state];
    ex.emit({ type: 'setState', source: frame.source.key, state: step.state, clear: true });
    return undefined;
  }
  const value = ex.value(frame, step.value!, `${path}/value`, storable(declaration.step.valueType));
  const items = Array.isArray(value) ? value as readonly RuntimeValue[] : [value];
  if (items.some(item => typeof item === 'string' && item.length > MAX_STATE_STRING))
    ex.fail(frame, `${path}/value`, 'range', `State strings hold at most ${MAX_STATE_STRING} characters`);
  const stored = (Array.isArray(value) ? [...value] : value) as StateValue;
  ex.writeSlot(frame.source, frame, path, 'state', step.state, stored);
  ex.emit({ type: 'setState', source: frame.source.key, state: step.state, value: stored as JsonValue });
  return undefined;
}

export async function spendStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'spend' }>, path: string): Promise<undefined> {
  const handle = resourceHandle(ex, frame, step.resource, `${path}/resource`);
  if ('track' in handle.target && UNSPENDABLE_TRACKS.includes(handle.target.track))
    ex.fail(frame, `${path}/resource`, 'resource', 'Scars and permanently marked HP cannot pay a cost');
  const amount = wholeAmount(ex, frame, step.amount, `${path}/amount`);
  const pool = readPool(ex, frame, handle, `${path}/resource`);
  const next = pool.marks ? pool.current + amount : pool.current - amount;
  if (pool.marks ? next > pool.max! : next < 0)
    throw new RuntimeFailure(path, 'unpayable', `Cannot pay ${amount} ${handle.id}: ${pool.marks
      ? `only ${pool.max! - pool.current} unmarked` : `only ${pool.current} available`}`, frame.calls, amount);
  writePool(ex, frame, handle, path, next, pool.source);
  ex.emit({ type: 'spend', resource: toJson(handle), amount, before: pool.current, after: next });
  return undefined;
}

export async function changeStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'change' }>, path: string): Promise<number> {
  const target = step.target ? ex.value(frame, step.target, `${path}/target`, 'actor') : undefined;
  const handle = resourceHandle(ex, frame, step.resource, `${path}/resource`, target);
  const pool = readPool(ex, frame, handle, `${path}/resource`);
  const track = 'track' in handle.target ? handle.target.track : undefined;
  const operation = step.operation;
  if (operation === 'gain' && pool.marks || operation === 'mark' && track !== undefined && CURRENT_TRACKS.includes(track))
    ex.fail(frame, `${path}/operation`, 'resource', 'Gain Hope or custom points; mark HP, Stress or Armor');
  if (track === 'permanentHp' && operation !== 'mark')
    ex.fail(frame, `${path}/operation`, 'resource', 'Permanently marked HP can only be marked');
  // Marking a custom pool subtracts from it, exactly like clearing.
  const lowers = operation === 'clear' || operation === 'mark' && !pool.marks;
  const room = pool.max === undefined ? Number.MAX_SAFE_INTEGER : Math.max(0, pool.max - pool.current);
  let amount: number;
  if (step.amount === 'all') {
    if (operation !== 'clear' && operation !== 'mark') ex.fail(frame, `${path}/amount`, 'amount', '"all" is only defined for clear or mark');
    if (!lowers && pool.max === undefined) ex.fail(frame, `${path}/amount`, 'amount', 'Cannot mark "all" of an uncapped pool');
    amount = lowers ? pool.current : room;
  } else amount = wholeAmount(ex, frame, step.amount, `${path}/amount`);
  let next: number;
  if (operation === 'set') {
    if (pool.max !== undefined && amount > pool.max)
      ex.fail(frame, `${path}/amount`, 'range', `Cannot set ${handle.id} to ${amount}; the maximum is ${pool.max}`);
    next = amount;
  } else if (operation === 'gain' && !track && pool.max !== undefined) {
    // A custom resource gains to min(room, before + n), which lowers a value that is above its current capacity (a lowered maximum, or a fuller group).
    next = Math.min(pool.max, pool.current + amount);
  } else {
    // Clearing HP stops at the healing floor: permanently marked HP plus locked HP, never above the HP slots.
    let floor = 0;
    if (track === 'hp' && operation === 'clear') {
      const actor = ex.actorSnapshot(frame, handle.actor, path);
      floor = Math.min(pool.current, pool.max!, (actor.tracks.permanentHp?.marked ?? 0) + Math.max(0, actor.lockedHp ?? 0));
    }
    next = lowers ? pool.current - Math.min(amount, pool.current - floor) : pool.current + Math.min(amount, room);
  }
  writePool(ex, frame, handle, path, next, pool.source);
  const actual = Math.abs(next - pool.current);
  ex.emit({ type: 'change', resource: toJson(handle), operation, requested: amount, amount: actual, before: pool.current, after: next });
  if (track !== undefined && handle.actor !== ex.ctx.actor) ex.foreignChange = ex.operations.length - 1;
  if (track === 'armor' && operation === 'clear' && handle.actor === ex.ctx.actor) await armorCleared(ex, amount, actual);
  return actual;
}

/**
 * An Armor clear of the acting character runs its equipped armor's `armor.cleared` rules, as `armorCleared` in lifecycle.ts does for the code-owned clears: each rule whose
 * condition holds (`event.armor {requested, cleared}`, read as the armor) stages its literal track changes for the actor, and its
 * report line names the armor's feature, else the armor.
 */
export async function armorCleared(ex: Execution, requested: number, cleared: number): Promise<void> {
  if (ex.clearingArmor) return;
  const armor = Object.values(ex.ctx.sources ?? {}).find(source => source.kind === 'armor' && !source.inactive);
  if (!armor) return;
  ex.clearingArmor = true;
  try {
    for (const [index, rule] of armor.automation.rules.entries()) {
      if (rule.trigger.type !== 'event' || rule.trigger.event !== 'armor.cleared') continue;
      const at = `/rules/${index}`;
      const base = ex.frame(armor, rule.trigger);
      const scope = ex.at(base, `${at}/trigger`, () => eventValue(rule.trigger, { armor: { requested, cleared } }));
      const reacting = { ...ex.frame(armor, rule.trigger, scope), rule: rule.id };
      if (rule.condition !== undefined && !ex.boolean(reacting, rule.condition, `${at}/condition`)) continue;
      for (const [stepIndex, step] of rule.steps.entries()) {
        if (step.type !== 'change' || !isLiteralTrackChange(step)) continue;
        const amount = await changeStep(ex, reacting, step, `${at}/steps/${stepIndex}`);
        const text = literalTrackLine(armor.label ?? armor.name, step, amount);
        ex.reports.push(text);
        ex.emit({ type: 'report', source: armor.key, text });
      }
    }
  } finally { ex.clearingArmor = false; }
}

export async function changeFearStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'changeFear' }>, path: string): Promise<undefined> {
  const amount = wholeAmount(ex, frame, step.amount, `${path}/amount`);
  const fear = ex.staged.fear;
  const before = fear.value;
  if (step.operation === 'set' && amount > fear.max)
    ex.fail(frame, `${path}/amount`, 'range', `Cannot set Fear to ${amount}; the maximum is ${fear.max}`);
  fear.value = step.operation === 'set' ? amount : step.operation === 'gain'
    ? Math.min(fear.max, before + amount) : Math.max(0, before - amount);
  ex.emit({ type: 'changeFear', operation: step.operation, requested: amount, before, after: fear.value });
  return undefined;
}

export async function useStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'use' }>, path: string): Promise<undefined> {
  const declaration = frame.declared?.counters.get(step.counter);
  if (!declaration) return ex.fail(frame, `${path}/counter`, 'reference', `Undeclared counter "${step.counter}"`);
  const declarationFrame = { ...ex.sourceFrame(frame.source), trigger: undefined };
  const max = Math.max(ex.integer(declarationFrame, declaration.step.max, `${declaration.path}/max`, 0),
    counterOverride(ex.ctx, frame.source, step.counter));
  const used = ex.staged.sources[frame.source.key]?.counters?.[step.counter]?.used ?? 0;
  if (used >= max) ex.fail(frame, path, 'exhausted', `"${step.counter}" has no uses left (${used} of ${max} used)`);
  // A deferred use only requires a use left; a later rule of the source consumes it.
  if (step.deferred) return undefined;
  ex.writeSlot(frame.source, frame, path, 'counters', step.counter, { used: used + 1, per: declaration.step.per });
  ex.emit({ type: 'use', source: frame.source.key, counter: step.counter, used: used + 1, max });
  return undefined;
}

export async function consumeItemStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'consumeItem' }>, path: string): Promise<undefined> {
  const amount = ex.integer(frame, step.amount, `${path}/amount`, 1);
  const key = frame.source.key;
  const quantity = ex.staged.quantities[key];
  if (quantity === undefined) ex.fail(frame, path, 'inventory', `No quantity is known for "${frame.source.name}"`);
  if (amount > quantity) ex.fail(frame, `${path}/amount`, 'inventory', `Cannot consume ${amount}; only ${quantity} left`);
  ex.staged.quantities[key] = quantity - amount;
  ex.emit({ type: 'consumeItem', source: key, amount, before: quantity, after: quantity - amount });
  return undefined;
}

/** One unit of a catalog consumable or item for the acting character's inventory; the host adds it from its own catalog. */
export async function gainItemStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'gainItem' }>, _path: string): Promise<undefined> {
  ex.emit({ type: 'gainItem', source: frame.source.key, item: step.item });
  return undefined;
}

/**
 * Clears every spent use of the periods `through` names on every other source of the acting character
 * (counters and their mirrors in the sheet's `usage` map); the host applies the same reset to the saved sheet
 * (`AutomationBatch`, `SavedAutomationState.resetCounters` and the `usage` map). The operation carries how many spent uses the run
 * refreshed, for its report line.
 */
export async function refreshUsesStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'refreshUses' }>): Promise<undefined> {
  const periods = new Set<string>(REFRESH_PERIODS[step.through]);
  let refreshed = 0;
  for (const [key, record] of Object.entries(ex.staged.sources)) {
    if (key === frame.source.key || !record?.counters) continue;
    const kept = Object.fromEntries(Object.entries(record.counters).filter(([, counter]) => {
      if (!periods.has(counter.per)) return true;
      if (counter.used > 0) refreshed++;
      return false;
    }));
    if (Object.keys(kept).length === Object.keys(record.counters).length) continue;
    const { counters: _old, ...rest } = record;
    ex.staged.sources[key] = Object.keys(kept).length ? { ...rest, counters: kept } : rest;
  }
  ex.emit({ type: 'refreshUses', source: frame.source.key, through: step.through, refreshed });
  return undefined;
}

/**
 * Offers the spent limited uses of every character the run knows with a host-linked
 * listing (`ActorSnapshot.spentUses`: the acting character first, then the others), lets the player pick one and restores it on
 * the staged listing. Emits `{type: "restoreUse", source, holder, key, used, name}`, `used` being the uses spent as listed (the
 * host refuses the restore when the live sheet no longer shows them, 409). Fails when no use is spent.
 */
export async function restoreUseStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'restoreUse' }>, path: string): Promise<undefined> {
  const options: { id: string; label: string }[] = [];
  const found = new Map<string, { actor: ActorSnapshot; use: SpentUse }>();
  const actors = Object.values(ex.staged.actors).filter(actor => !actor.sheetless)
    .sort((a, b) => Number(b.id === ex.ctx.actor) - Number(a.id === ex.ctx.actor));
  for (const actor of actors) for (const use of actor.spentUses ?? []) {
    if (use.used < 1) continue;
    const id = `${actor.id}|${use.key}`;
    if (found.has(id)) continue;
    found.set(id, { actor, use });
    options.push({ id, label: `${actor.name}: ${use.name} (${use.used}/${use.max} used, ${use.per})` });
  }
  if (!options.length) ex.fail(frame, path, 'choice', engineText('blocked.restoreUse.none'));
  const answer = await ex.answer(path, ex.provider(frame, 'choose', path)({ prompt: step.prompt, options, min: 1, max: 1 }));
  const [id] = ex.selection(frame, answer, options.map(option => option.id), 1, 1, path);
  const { actor, use } = found.get(id)!;
  ex.emit({ type: 'restoreUse', source: frame.source.key, holder: actor.id, key: use.key, used: use.used, name: use.name,
    actorName: actor.name });
  // A later step of the run reads the listing as this restore left it.
  ex.staged.actors[actor.id] = { ...actor, spentUses: (actor.spentUses ?? []).map(item => item === use ? { ...item, used: item.used - 1 } : item) };
  return undefined;
}
