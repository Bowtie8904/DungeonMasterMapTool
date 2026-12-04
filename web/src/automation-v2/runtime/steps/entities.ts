// Step handlers for a source's entities: createEntity, updateEntity, removeEntity and summonEntities.

import { formatText } from '../../../core/util/text-template';
import { isLocalId, MAX_ENTITY_STATS, MAX_STATE_ITEMS, pluralName, sharedPlural, sharedText, type EntityState } from '../daggerheart';
import { EntityRef } from '../../evaluate';
import type { NumberValue, Step, Value } from '../../schema';
import { SUMMON_REQUESTED_ROLL } from '../../validate';
import { ruleText, stepText } from '../../required-texts';
import { type RuntimeSource, type SummonPool, type SummonRequest, type RuntimeEvent, declarationsOf, entityPoolSteps, type Frame } from '../context';
import { eventValue } from '../events';
import type { Execution } from '../execution';
import { groupMembers } from '../pools';
import { removeHeld } from './effects';
import { changeStep } from './resources';

export const STAT_KEY = /^[A-Za-z_][A-Za-z0-9_]{0,127}$/;
export const MAX_ENTITY_NAME = 240;

/**
 * Why `additions` (entities per pool ID) cannot be summoned, in v1 `summonProblem`'s words, or null when they can.
 * Empty selections are not a problem (the summon itself requires at least one entity).
 */
export function summonProblem(request: Pick<SummonRequest, 'pools' | 'perAction' | 'total' | 'room'>,
  additions: Readonly<Record<string, number>>): string | null {
  let sum = 0;
  for (const [id, n] of Object.entries(additions)) {
    if (n === 0) continue;
    const pool = request.pools.find(item => item.id === id);
    if (!pool) return 'That circle is not unlocked.';
    if (!Number.isInteger(n) || n < 0) return 'Enter whole numbers of Entities.';
    if (n > pool.space) return sharedText('blocked.summon.poolSpace', { label: pool.label, amount: pool.space, name: pool.space === 1 ? pool.name : pluralName(pool.name) });
    sum += n;
  }
  if (sum > request.perAction) return sharedPlural('blocked.summon.perAction', request.perAction, { amount: request.perAction });
  if (request.room !== null && request.total !== null && sum > request.room)
    return sharedPlural('blocked.summon.total', request.total, { amount: request.total, room: request.room });
  return null;
}

/** The label of the rule a frame runs for (inside a template, the rule that called it): a transform or summon prompt. */
export function promptLabel(frame: Frame): string {
  const id = frame.rule ?? frame.caller ?? '';
  return ruleText(frame.source.automation.rules.find(item => item.id === id) ?? { id }, 'label');
}

export function entityStats(ex: Execution, frame: Frame, stats: Record<string, NumberValue>, path: string): Record<string, number> {
  const out: Record<string, number> = {};
  for (const [key, value] of Object.entries(stats)) {
    if (!STAT_KEY.test(key)) ex.fail(frame, `${path}/${key}`, 'value', `"${key}" is not a valid stat name`);
    out[key] = ex.number(frame, value, `${path}/${key}`);
  }
  return out;
}

/**
 * The entity pools of the active sources, as v1 `summonCircles` finds them: the first source that counts entities in a
 * pool names them, a pool no active source defines is skipped, and pools follow v1's resource order. `room` is the group limit
 * of the first pool whose resource declares a `groupMax`.
 */
export function entityPools(ex: Execution, from: RuntimeSource): { pools: (SummonPool & { source: RuntimeSource; resource: string })[];
  total: number | null; held: number; room: number | null } {
  const sources = ex.poolSources(from);
  const members = groupMembers(sources);
  const stored = (ex.evaluationState ?? ex.staged).pools ?? {};
  const found = new Map<string, SummonPool & { source: RuntimeSource; resource: string; rank: number;
    group?: { source: RuntimeSource; resource: string; name: string; key?: string } }>();
  sources.forEach((source, index) => {
    if (source.inactive) return;
    const declared = declarationsOf(source.automation);
    for (const step of entityPoolSteps(source.automation)) {
      const own = declared.resources.get(step.resource)?.step;
      const pool = own ? own.pool : declared.bindings.get(step.resource)?.step.pool;
      let id: string, label: string, held: number, max: number | undefined, rank: number;
      let group: { source: RuntimeSource; resource: string; name: string; key?: string } | undefined;
      if (pool !== undefined) {
        const { key, definition } = ex.resolve(source, pool);
        if (!definition || found.has(`pool:${key}`)) continue;
        const defined = declarationsOf(definition.source.automation).resources.get(definition.resource)!.step;
        id = `pool:${key}`; label = defined.label;
        held = stored[key] ?? ex.initialValue(definition.source, definition.resource);
        max = ex.resourceMax(definition.source, definition.resource);
        rank = members.get(key)?.rank ?? Number.MAX_SAFE_INTEGER;
        if (defined.group !== undefined && defined.groupMax !== undefined)
          group = { source: definition.source, resource: definition.resource, name: defined.group, key };
      } else if (own) {
        id = `local:${source.key}/${step.resource}`;
        if (found.has(id)) continue;
        label = own.label; held = ex.resourceValue(source, step.resource); max = ex.resourceMax(source, step.resource);
        rank = (source.poolOrder ?? index) * MAX_STATE_ITEMS + [...declared.resources.keys()].indexOf(step.resource);
        if (own.group !== undefined && own.groupMax !== undefined) group = { source, resource: step.resource, name: own.group };
      } else continue;
      found.set(id, { id, name: step.name, label, held, space: Math.max(0, (max ?? Infinity) - held), source, resource: step.resource, rank, group });
    }
  });
  const pools = [...found.values()].sort((a, b) => a.rank - b.rank);
  const first = pools.find(pool => pool.group);
  if (!first) return { pools, total: null, held: 0, room: null };
  const { source, resource, name, key } = first.group!;
  const total = Math.max(0, Math.floor(ex.groupMax(source, resource)));
  let held = 0;
  // v1 counts every resource of the group by its stored value (absent is 0).
  if (key !== undefined) { for (const [other, member] of members) if (member.group === name) held += stored[other] ?? 0; }
  else for (const [other, entry] of declarationsOf(source.automation).resources)
    if (entry.step.pool === undefined && entry.step.group === name) held += ex.resourceValue(source, other);
  return { pools, total, held, room: Math.max(0, total - held) };
}

export async function createEntityStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'createEntity' }>, path: string): Promise<EntityRef> {
  if (!isLocalId(step.kind)) ex.fail(frame, `${path}/kind`, 'value', `"${step.kind}" is not a valid entity kind`);
  const name = typeof step.name === 'string' ? step.name.trim() : '';
  if (!name || name.length > MAX_ENTITY_NAME) ex.fail(frame, `${path}/name`, 'value', `Entity names are 1-${MAX_ENTITY_NAME} characters`);
  const stats = entityStats(ex, frame, step.stats, `${path}/stats`);
  if (Object.keys(stats).length > MAX_ENTITY_STATS) ex.fail(frame, `${path}/stats`, 'limit', `Entities hold at most ${MAX_ENTITY_STATS} stats`);
  const state = ex.sourceRecord(frame.source, frame, path);
  const entities = state.entities ?? [];
  if (entities.length >= MAX_STATE_ITEMS) ex.fail(frame, path, 'limit', `A source holds at most ${MAX_STATE_ITEMS} entities`);
  const prefix = `${step.kind}-`;
  const next = 1 + entities.reduce((highest, entity) => {
    const suffix = entity.id.startsWith(prefix) ? entity.id.slice(prefix.length) : '';
    return /^\d{1,15}$/.test(suffix) ? Math.max(highest, Number(suffix)) : highest;
  }, 0);
  const id = `${prefix}${next}`;
  if (!isLocalId(id)) ex.fail(frame, `${path}/kind`, 'value', `The entity ID "${id}" is too long; use a shorter kind`);
  entities.push({ id, kind: step.kind, name, stats });
  state.entities = entities;
  ex.emit({ type: 'createEntity', source: frame.source.key, id, kind: step.kind, name, stats });
  return new EntityRef(frame.source.key, id);
}

export function ownedEntity(ex: Execution, frame: Frame, value: Value, path: string): { entity: EntityState; source: RuntimeSource } {
  const ref = ex.value(frame, value, path, 'entity') as EntityRef;
  const entity = ex.at(frame, path, () => ex.entity(ref));
  const source = ex.sourceOf(frame, ref.source, path);
  ex.sourceRecord(source, frame, path);
  return { entity, source };
}

export async function updateEntityStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'updateEntity' }>, path: string): Promise<undefined> {
  const { entity, source } = ownedEntity(ex, frame, step.entity, `${path}/entity`);
  const changes = entityStats(ex, frame, step.stats, `${path}/stats`);
  const stats = { ...entity.stats };
  for (const [key, value] of Object.entries(changes)) {
    if (step.operation === 'add') {
      if (!Object.hasOwn(stats, key)) ex.fail(frame, `${path}/stats/${key}`, 'reference', `Entity "${entity.id}" has no stat "${key}"`);
      stats[key] += value;
      if (!Number.isFinite(stats[key])) ex.fail(frame, `${path}/stats/${key}`, 'number', 'Calculation produced a nonfinite number');
    } else stats[key] = value;
  }
  if (Object.keys(stats).length > MAX_ENTITY_STATS) ex.fail(frame, `${path}/stats`, 'limit', `Entities hold at most ${MAX_ENTITY_STATS} stats`);
  entity.stats = stats;
  ex.emit({ type: 'updateEntity', source: source.key, id: entity.id, operation: step.operation, stats });
  return undefined;
}

export async function removeEntityStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'removeEntity' }>, path: string): Promise<undefined> {
  const { entity, source } = ownedEntity(ex, frame, step.entity, `${path}/entity`);
  const state = ex.staged.sources[source.key];
  state.entities = state.entities!.filter(other => other !== entity);
  const holder = `entity:${source.key}/${entity.id}`;
  const effects = ex.entityEffects.get(holder);
  if (effects) removeHeld(ex, holder, effects, () => true, 'holder removed');
  ex.emit({ type: 'removeEntity', source: source.key, id: entity.id });
  return undefined;
}

export async function summonEntitiesStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'summonEntities' }>, path: string): Promise<undefined> {
  if (ex.requestedRoll) ex.fail(frame, path, 'context', SUMMON_REQUESTED_ROLL);
  const perAction = Math.max(0, Math.floor(ex.number(frame, step.count, `${path}/count`)));
  const { pools, total, held, room } = ex.at(frame, path, () => entityPools(ex, frame.source));
  // v1 actionBlocker: "Your Entity limit is reached" when the group is full or no pool has room.
  if (room !== null && room <= 0 || !pools.some(pool => pool.space > 0))
    ex.fail(frame, path, 'unavailable', formatText(stepText(step, 'unavailable'), { source: frame.source.name }));
  const request: SummonRequest = { prompt: promptLabel(frame),
    pools: pools.map(({ id, name, label, held: count, space }) => ({ id, name, label, held: count, space })), perAction, total, held, room };
  const answer = await ex.answer(path, ex.provider(frame, 'summonEntities', path)(request));
  if (typeof answer !== 'object' || answer === null || Array.isArray(answer))
    ex.fail(frame, path, 'interaction', 'Expected a number of entities per pool');
  const additions = answer as Readonly<Record<string, number>>;
  const problem = summonProblem(request, additions);
  if (problem) ex.fail(frame, path, 'interaction', problem);
  const picked = pools.filter(pool => (additions[pool.id] ?? 0) !== 0);
  if (!picked.length) ex.fail(frame, path, 'interaction', 'Choose at least one Entity to summon.');
  const main = frame.source.key;
  for (const pool of picked) {
    const count = additions[pool.id];
    // The pool's source adds them (it can change the resource) and reacts to them, as its own part of the run.
    ex.switchSegment(pool.source.key, main);
    const own = { ...ex.frame(pool.source, frame.trigger), rule: frame.rule };
    await changeStep(ex, own, { type: 'change', resource: { resource: pool.resource }, operation: 'gain', amount: count }, path);
    ex.emit({ type: 'summonEntities', source: pool.source.key, name: pool.name, label: pool.label, count });
    const event: RuntimeEvent = { entities: { resource: pool.resource, count } };
    for (const [index, item] of pool.source.automation.rules.entries()) {
      if (item.trigger.type !== 'event' || item.trigger.event !== 'entities.summoned') continue;
      const at = `/rules/${index}`;
      const scope = ex.at(own, `${at}/trigger`, () => eventValue(item.trigger, event));
      const reacting = { ...ex.frame(pool.source, item.trigger, scope), rule: item.id };
      if (item.condition !== undefined && !ex.boolean(reacting, item.condition, `${at}/condition`)) continue;
      await ex.steps(reacting, item.steps, `${at}/steps`);
    }
  }
  ex.switchSegment(main, main);
  return undefined;
}
