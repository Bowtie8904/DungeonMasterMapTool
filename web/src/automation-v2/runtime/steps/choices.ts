// Step handlers that ask the player: choose, selectTargets, selectEntities, selectDice and requestAmount.

import type { EntityState } from '../daggerheart';
import { ActorRef, describe, dieRecord, EntityRef, RollRef, type ActorSnapshot, type RuntimeValue } from '../../evaluate';
import type { Step } from '../../schema';
import { type DiceRequest, type Frame, child } from '../context';
import type { Execution } from '../execution';

export async function chooseStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'choose' }>, path: string): Promise<RuntimeValue> {
  const { options, min, max: limit } = choiceOptions(ex, frame, step, path);
  if (limit === 0) return Object.freeze([]);
  const answer = await ex.answer(path, ex.provider(frame, 'choose', path)({ prompt: step.prompt, options, min, max: limit,
    ...(step.inline && { binding: step.as }) }));
  return Object.freeze(ex.selection(frame, answer, options.map(option => option.id), min, limit, path));
}

/**
 * The options a `choose` step offers now and its bounds (`max` limited to the options), or a failure; also read by the
 * rest dialog for a downtime move's choices (`ruleChoice`).
 */
export function choiceOptions(ex: Execution, frame: Frame, step: Extract<Step, { type: 'choose' }>, path: string, checkAvailable = true): { options: { id: string; label: string }[]; min: number; max: number } {
  if (step.inline && (!step.options || step.optionsFrom || step.min !== 1 || step.max !== 1
      || step.options.some(option => option.condition !== undefined)))
    ex.fail(frame, `${path}/inline`, 'presentation', 'An inline choice needs unconditional explicit options and exactly one selection');
  const options: { id: string; label: string }[] = [];
  if (step.options) {
    step.options.forEach((option, j) => {
      if (option.condition === undefined || ex.boolean(frame, option.condition, `${path}/options/${j}/condition`))
        options.push({ id: option.id, label: option.label });
    });
  } else if (step.optionsFrom) {
    const from = step.optionsFrom;
    const items = ex.value(frame, from.collection, `${path}/optionsFrom/collection`);
    if (!Array.isArray(items)) ex.fail(frame, `${path}/optionsFrom/collection`, 'type', `Expected a collection, got ${describe(items)}`);
    if (frame.locals.has(from.item)) ex.fail(frame, `${path}/optionsFrom/item`, 'duplicate', `"locals.${from.item}" already exists`);
    for (const item of items as readonly RuntimeValue[]) {
      const scoped = child(frame);
      scoped.depth = frame.depth;
      scoped.locals.set(from.item, item);
      if (from.condition !== undefined && !ex.boolean(scoped, from.condition, `${path}/optionsFrom/condition`)) continue;
      const id = ex.value(scoped, from.id, `${path}/optionsFrom/id`, 'string') as string;
      if (options.some(option => option.id === id)) ex.fail(frame, `${path}/optionsFrom/id`, 'duplicate', `Duplicate choice "${id}"`);
      options.push({ id, label: ex.value(scoped, from.label, `${path}/optionsFrom/label`, 'string') as string });
    }
  } else ex.fail(frame, path, 'choice', 'A choice requires options or optionsFrom');
  const { min, max } = ex.bounds(frame, step, path);
  if (checkAvailable) ex.available(frame, options.length, min, 'blocked.atLeast.options', path);
  return { options, min, max: Math.min(max, options.length) };
}

export async function selectTargetsStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'selectTargets' }>, path: string): Promise<RuntimeValue> {
  const candidates: ActorSnapshot[] = [];
  // Only actors with a snapshot are offered: a party member known by identity alone could be chosen but never acted on
  // (host-linked actor data, task K). The party tells whether a snapshot actor's player is connected.
  const connected = new Map((ex.ctx.party ?? []).map(member => [member.id, member.connected]));
  for (const actor of Object.values(ex.staged.actors)) {
    // An actor known by identity only is offered to `anyActor` alone.
    if (actor.sheetless && step.from !== 'anyActor') continue;
    if (step.from === 'connectedParty' && (actor.connected ?? connected.get(actor.id)) !== true && actor.id !== ex.ctx.actor) continue;
    if (actor.id === ex.ctx.actor && !step.includeSelf) continue;
    if (step.filter !== undefined) {
      const scoped = child(frame, { candidate: new ActorRef(actor.id) });
      scoped.depth = frame.depth;
      if (!ex.boolean(scoped, step.filter, `${path}/filter`)) continue;
    }
    candidates.push(actor);
  }
  const { min, max } = ex.bounds(frame, step, path);
  ex.available(frame, candidates.length, min, 'blocked.atLeast.targets', path);
  // Every candidate, without a prompt.
  if (step.all) {
    if (candidates.length > max)
      ex.fail(frame, `${path}/max`, 'choice', `${candidates.length} targets are available, more than the ${max} this step allows`);
    return Object.freeze(candidates.map(actor => new ActorRef(actor.id)));
  }
  const limit = Math.min(max, candidates.length);
  if (limit === 0) return Object.freeze([]);
  const answer = await ex.answer(path, ex.provider(frame, 'selectTargets', path)({ prompt: step.prompt,
    candidates: candidates.map(actor => ({ id: actor.id, name: actor.name })), min, max: limit }));
  return Object.freeze(ex.selection(frame, answer, candidates.map(actor => actor.id), min, limit, path).map(id => new ActorRef(id)));
}

export async function selectEntitiesStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'selectEntities' }>, path: string): Promise<RuntimeValue> {
  if (!frame.declared?.entities.has(step.kind))
    ex.fail(frame, `${path}/kind`, 'reference', `This source creates no "${step.kind}" entities`);
  const candidates: EntityState[] = [];
  for (const entity of ex.staged.sources[frame.source.key]?.entities ?? []) {
    if (entity.kind !== step.kind) continue;
    if (step.filter !== undefined) {
      const scoped = child(frame, { candidate: new EntityRef(frame.source.key, entity.id) });
      scoped.depth = frame.depth;
      if (!ex.boolean(scoped, step.filter, `${path}/filter`)) continue;
    }
    candidates.push(entity);
  }
  const { min, max } = ex.bounds(frame, step, path);
  ex.available(frame, candidates.length, min, 'blocked.atLeast.entities', path, { kind: step.kind });
  const limit = Math.min(max, candidates.length);
  if (limit === 0) return Object.freeze([]);
  const answer = await ex.answer(path, ex.provider(frame, 'selectEntities', path)({ prompt: step.prompt,
    candidates: candidates.map(entity => ({ id: entity.id, kind: entity.kind, name: entity.name })), min, max: limit }));
  return Object.freeze(ex.selection(frame, answer, candidates.map(entity => entity.id), min, limit, path)
    .map(id => new EntityRef(frame.source.key, id)));
}

/**
 * The player picks dice of a roll in a dice picker; binds their positions in the roll's `dice`, ascending. Too few
 * selectable dice fail the run with code `nodice` before anything is asked, so an after-roll rule with no die to pick is left
 * off the chat card.
 */
export async function selectDiceStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'selectDice' }>, path: string): Promise<RuntimeValue> {
  const roll = ex.value(frame, step.roll, `${path}/roll`, 'roll') as RollRef;
  const dice: DiceRequest['dice'] = [];
  roll.data.dice.forEach((die, i) => {
    if (step.where !== undefined) {
      const scoped = child(frame, { die: dieRecord(die, i) });
      scoped.depth = frame.depth;
      if (!ex.boolean(scoped, step.where, `${path}/where`)) return;
    }
    dice.push({ index: i, sides: die.sides, face: die.face, kept: die.kept, source: die.source });
  });
  const { min, max } = ex.bounds(frame, step, path);
  if (dice.length < min)
    ex.fail(frame, path, 'nodice', `At least ${min} ${min === 1 ? 'die is' : 'dice are'} required, but only ${dice.length} can be selected`);
  const limit = Math.min(max, dice.length);
  if (limit === 0) return Object.freeze([]);
  const answer = await ex.answer(path, ex.provider(frame, 'selectDice', path)({ prompt: step.prompt, dice, min, max: limit }));
  if (!Array.isArray(answer) || answer.some(index => typeof index !== 'number'))
    ex.fail(frame, path, 'interaction', 'The selection must be a list of die indexes');
  const chosen = answer as number[];
  if (new Set(chosen).size !== chosen.length) ex.fail(frame, path, 'interaction', 'The selection contains duplicates');
  const unknown = chosen.find(index => !dice.some(die => die.index === index));
  if (unknown !== undefined) ex.fail(frame, path, 'interaction', `Die ${unknown} cannot be selected`);
  if (chosen.length < min || chosen.length > limit)
    ex.fail(frame, path, 'interaction', `Select ${min === limit ? min : `${min} to ${limit}`}, got ${chosen.length}`);
  return Object.freeze([...chosen].sort((a, b) => a - b));
}

export async function requestAmountStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'requestAmount' }>, path: string): Promise<number> {
  const { min, max } = ex.bounds(frame, step, path);
  const answer = await ex.answer(path, ex.provider(frame, 'requestAmount', path)({ prompt: step.prompt, min, max, as: step.as,
    ...(step.inline && { binding: step.as }), ...step.submit !== undefined && { submit: step.submit } }));
  if (typeof answer !== 'number' || !Number.isInteger(answer) || answer < min || answer > max)
    ex.fail(frame, path, 'interaction', `Enter a whole number from ${min} to ${max}`);
  return answer;
}
