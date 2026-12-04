// Step handlers that apply and remove effects and switch modes: applyEffect, removeEffect, setMode and clearMode.

import { formatText } from '../../../core/util/text-template';
import { randomId } from '../../../random-id';
import { isLocalId } from '../daggerheart';
import { ActorRef, describe, EffectRef, EntityRef, MAX_RUNTIME_ITEMS, toJson, type JsonValue } from '../../evaluate';
import type { Effect, Step } from '../../schema';
import type { Frame } from '../context';
import type { Execution } from '../execution';

/**
 * Fills `{name}` placeholders of an applied effect's text, its name and its own rules' labels and descriptions from
 * its evaluated bindings (validation checks that each placeholder names a scalar binding). The holder keeps the filled texts.
 */
export function fillBoundTexts(definition: Pick<Effect, 'name' | 'text' | 'automation'>, bindings: Readonly<Record<string, unknown>>): void {
  const vars = Object.fromEntries(Object.entries(bindings).map(([key, value]) => [key, String(value)]));
  if (definition.text !== undefined) definition.text = formatText(definition.text, vars);
  definition.name = formatText(definition.name, vars);
  for (const rule of definition.automation?.rules ?? []) {
    if (rule.label !== undefined) rule.label = formatText(rule.label, vars);
    if (rule.description !== undefined) rule.description = formatText(rule.description, vars);
  }
}

/** The scalar values of evaluated effect bindings, as a held instance's `params` (`effectParam`). */
export function scalarParams(values: Readonly<Record<string, unknown>>): Record<string, number | string | boolean> {
  return Object.fromEntries(Object.entries(values).filter(([, value]) => typeof value === 'number' && Number.isFinite(value)
    || typeof value === 'string' || typeof value === 'boolean')) as Record<string, number | string | boolean>;
}


export function heldEffects(ex: Execution, frame: Frame, holder: string, path: string): { id: string; key: string; source?: string; protected?: boolean; group?: string; tags?: readonly string[] }[] {
  if (holder.startsWith('entity:')) {
    let list = ex.entityEffects.get(holder);
    if (!list) { list = []; ex.entityEffects.set(holder, list); }
    return list;
  }
  return ex.actorSnapshot(frame, holder, path).effects;
}

export function removeHeld(ex: Execution, holder: string, list: { id: string; key: string; source?: string; protected?: boolean; group?: string; tags?: readonly string[] }[],
  match: (effect: { id: string; key: string; source?: string }) => boolean, reason: string): void {
  for (let i = list.length - 1; i >= 0; i--) {
    if (!match(list[i])) continue;
    const [removed] = list.splice(i, 1);
    ex.emit({ type: 'removeEffect', holder, id: removed.id, key: removed.key, reason });
  }
}

export function newEffectId(ex: Execution, frame: Frame, path: string): string {
  const id = ex.ctx.createId ? ex.ctx.createId() : randomId();
  if (typeof id !== 'string' || id.length < 1 || id.length > 300)
    ex.fail(frame, path, 'value', 'The effect ID provider must return 1-300 characters');
  return id;
}

/** Applies an effect definition to a holder; bindings are evaluated now and become the effect's params. */
export function applyDefinition(ex: Execution, frame: Frame, effect: Effect, holder: string, path: string): EffectRef {
  const bindings = Object.fromEntries(Object.entries(effect.bindings ?? {})
    .map(([key, value]) => [key, toJson(ex.value(frame, value, `${path}/bindings/${key}`))]));
  const list = heldEffects(ex, frame, holder, path);
  // A grouped effect first replaces the holder's other effects of its group, then its stacking applies.
  if (effect.group !== undefined)
    removeHeld(ex, holder, list, other => (other as { group?: string }).group === effect.group && !(other as { protected?: boolean }).protected, 'replaced');
  if (effect.stacking === 'replaceKey') removeHeld(ex, holder, list, other => other.key === effect.key && !(other as { protected?: boolean }).protected, 'replaced');
  // ReplaceSourceEverywhere replaces on the holder as replaceSource; the host's batch removes the caster's effect of that
  // key and source from every other character (AutomationBatch.removeCasterEffects, v1 exclusiveSource), which only the host knows.
  else if (effect.stacking === 'replaceSource' || effect.stacking === 'replaceSourceEverywhere')
    removeHeld(ex, holder, list, other => other.key === effect.key && other.source === frame.source.key
      && !(other as { protected?: boolean }).protected
      && !(effect.stacking === 'replaceSourceEverywhere' && ex.appliedEffects.has(other.id)), 'replaced');
  if (list.length >= MAX_RUNTIME_ITEMS) ex.fail(frame, path, 'limit', `A holder carries at most ${MAX_RUNTIME_ITEMS} effects`);
  const id = newEffectId(ex, frame, path);
  ex.appliedEffects.add(id);
  list.push({ id, key: effect.key, source: frame.source.key, ...effect.group !== undefined && { group: effect.group },
    ...effect.tags !== undefined && { tags: [...effect.tags] }, ...Object.keys(bindings).length && { params: scalarParams(bindings) } });
  const { bindings: _unused, ...definition } = structuredClone(effect);
  // The locked HP is evaluated as the effect is applied, and the instance carries the whole number.
  if (effect.lockedHp !== undefined) {
    const locked = ex.number(frame, effect.lockedHp, `${path}/lockedHp`);
    if (!Number.isInteger(locked) || locked < 1 || locked > 1000) ex.fail(frame, `${path}/lockedHp`, 'value', 'Locked HP is a whole number from 1 to 1000');
    definition.lockedHp = locked;
  }
  // An effect with bindings carries its text with the placeholders filled from them (validated as scalars); its
  // name and its own rules' labels and descriptions too.
  if (effect.bindings !== undefined) fillBoundTexts(definition, bindings);
  ex.emit({ type: 'applyEffect', holder, id, source: frame.source.key, effect: definition as unknown as JsonValue, params: bindings });
  return new EffectRef(holder, id, effect.key);
}

export async function applyEffectStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'applyEffect' }>, path: string): Promise<EffectRef> {
  let holder = ex.ctx.actor;
  if (step.target) {
    const target = ex.value(frame, step.target, `${path}/target`);
    if (target instanceof ActorRef) holder = ex.actorSnapshot(frame, target.id, `${path}/target`).id;
    else if (target instanceof EntityRef) {
      ex.at(frame, `${path}/target`, () => ex.entity(target));
      holder = `entity:${target.source}/${target.id}`;
    } else ex.fail(frame, `${path}/target`, 'type', `Expected an actor or entity, got ${describe(target)}`);
  }
  return applyDefinition(ex, frame, step.effect, holder, `${path}/effect`);
}

export async function removeEffectStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'removeEffect' }>, path: string): Promise<undefined> {
  // The running effect instance itself (an effect's own rule), not every effect of its key; nothing when it already ended.
  if (step.self) {
    if (frame.source.kind !== 'effect' || !frame.source.key.startsWith('effect:'))
      ex.fail(frame, `${path}/self`, 'context', 'Only an effect\'s own rules can end the effect itself');
    const id = frame.source.key.slice('effect:'.length);
    removeHeld(ex, ex.ctx.actor, heldEffects(ex, frame, ex.ctx.actor, path), effect => effect.id === id
      && !(effect as { protected?: boolean }).protected, 'removed');
    return undefined;
  }
  const target = step.target ? ex.value(frame, step.target, `${path}/target`, 'actor') as ActorRef : new ActorRef(ex.ctx.actor);
  // A protected (DM-managed) effect is kept, as v1's removeEffects skips it and the host refuses to remove it.
  removeHeld(ex, target.id, heldEffects(ex, frame, target.id, `${path}/target`), effect => effect.key === step.key
    && !(effect as { protected?: boolean }).protected && (!step.fromSource || effect.source === frame.source.key), 'removed');
  return undefined;
}

export function dropMode(ex: Execution, frame: Frame, group: string, path: string): void {
  const current = ex.staged.sources[frame.source.key]?.modes?.[group];
  if (!current?.effect) return;
  const effectId = current.effect;
  removeHeld(ex, ex.ctx.actor, heldEffects(ex, frame, ex.ctx.actor, path), effect =>
    effect.id === effectId, 'mode changed');
}

export async function setModeStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'setMode' }>, path: string): Promise<undefined> {
  if (!frame.declared?.modes.has(step.group)) ex.fail(frame, `${path}/group`, 'reference', `This source has no mode group "${step.group}"`);
  if (!isLocalId(step.group)) ex.fail(frame, `${path}/group`, 'value', `"${step.group}" is not a valid mode group`);
  if (!isLocalId(step.mode)) ex.fail(frame, `${path}/mode`, 'value', `"${step.mode}" is not a valid mode ID`);
  dropMode(ex, frame, step.group, path);
  const effect = applyDefinition(ex, frame, step.effect, ex.ctx.actor, `${path}/effect`);
  ex.writeSlot(frame.source, frame, path, 'modes', step.group, { mode: step.mode, effect: effect.id });
  ex.emit({ type: 'setMode', source: frame.source.key, group: step.group, mode: step.mode, effect: effect.id });
  return undefined;
}

export async function clearModeStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'clearMode' }>, path: string): Promise<undefined> {
  if (!frame.declared?.modes.has(step.group)) ex.fail(frame, `${path}/group`, 'reference', `This source has no mode group "${step.group}"`);
  const modes = ex.staged.sources[frame.source.key]?.modes;
  if (!modes || !Object.hasOwn(modes, step.group)) return undefined;
  dropMode(ex, frame, step.group, path);
  ex.sourceRecord(frame.source, frame, path);
  delete modes[step.group];
  ex.emit({ type: 'clearMode', source: frame.source.key, group: step.group });
  return undefined;
}
