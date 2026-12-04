// Where shared pools live: the character-level pool map keys, the source that defines each pool, and resource groups.

import { MAX_STATE_ITEMS } from './daggerheart';
import { EvaluationError } from '../evaluate';
import type { Automation } from '../schema';
import { type RuntimeSource, declarationsOf } from './context';

/**
 * The key of the holder's mirror of pool `pool` of the character `actor` (a `bindPool {actor: "source"}` binding) in the
 * character-level resources map. The host keeps it equal to that character's pool and applies the holder's spends of it there.
 */
export const sourcePoolKey = (actor: string, pool: string): string => `source:${actor}:${pool}`;
/** Whether a resources-map key is a mirror of another character's pool (see `sourcePoolKey`). */
export const isSourcePoolKey = (key: string): boolean => key.startsWith('source:');

/** The label of a mirrored pool: the `label` of a binding of the sources that resolves to `key`, else its pool ID. */
export function sourcePoolLabel(sources: Iterable<RuntimeSource>, key: string): string {
  for (const source of sources) {
    if (source.applier === undefined) continue;
    for (const binding of poolDeclarations(source.automation).bound)
      // A binding of another character's pool names it with its required label.
      if (binding.actor === 'source' && sourcePoolKey(source.applier, binding.pool) === key) return binding.label!;
  }
  return key.slice(key.lastIndexOf(':') + 1);
}

/** The pools a source shares (its `resource {pool}` declarations) and binds (`bindPool`), in declaration order. */
export function poolDeclarations(automation: Automation): { shared: { id: string; pool: string }[];
  bound: { id: string; pool: string; access: 'read' | 'write'; actor?: 'source'; label?: string }[] } {
  const declared = declarationsOf(automation);
  return {
    shared: [...declared.resources.entries()].flatMap(([id, declaration]) => declaration.step.pool === undefined ? []
      : [{ id, pool: declaration.step.pool }]),
    bound: [...declared.bindings.entries()].map(([id, { step }]) => ({ id, pool: step.pool, access: step.access,
      ...step.actor && { actor: step.actor }, ...step.label !== undefined && { label: step.label } })),
  };
}

/** The source and local resource ID that define a shared pool (its label, initial value and maximum). */
export interface PoolDefinition { source: RuntimeSource; resource: string }

/**
 * Where `pool`, as seen from `from`, is stored: the key of the sheet's character-level pool map (the legacy `resources`
 * map v1 also reads), and the active source that defines it, if any. The key is the borrowed-card prefix plus the pool
 * when `from` belongs to a borrowed card whose card or spells share that pool, else the pool ID itself. Several
 * active sources may share one pool; they share one value, and the last of them in sheet order defines it, as v1's
 * `resourceDefinitions` keeps the last definition of an ID.
 */
export function resolvePool(sources: Iterable<RuntimeSource>, from: RuntimeSource, pool: string): { key: string; definition?: PoolDefinition } {
  // An effect's binding of its applier's pool reads the host-kept mirror, which no source of the holder defines.
  if (from.applier !== undefined && poolDeclarations(from.automation).bound.some(item => item.pool === pool && item.actor === 'source'))
    return { key: sourcePoolKey(from.applier, pool) };
  const list = [...sources];
  const scope = from.poolScope ?? '';
  const sharedInScope = (source: RuntimeSource) => (source.poolScope ?? '') === scope
    && poolDeclarations(source.automation).shared.some(item => item.pool === pool);
  const key = scope && (sharedInScope(from) || list.some(sharedInScope)) ? `${scope}${pool}` : pool;
  const definition = poolDefinitionByKey(list, key);
  return { key, ...definition && { definition } };
}

/** The active source that defines the pool stored under `key` (the last in v1's resource order), if any. */
export function poolDefinitionByKey(sources: Iterable<RuntimeSource>, key: string): PoolDefinition | undefined {
  const pool = key.slice(key.lastIndexOf('/') + 1);
  let definition: PoolDefinition | undefined;
  let rank = -Infinity;
  let index = 0;
  for (const source of sources) {
    const position = source.poolOrder ?? index++;
    if (source.inactive || `${source.poolScope ?? ''}${pool}` !== key) continue;
    const shared = poolDeclarations(source.automation).shared.find(item => item.pool === pool);
    if (shared && position >= rank) { definition = { source, resource: shared.id }; rank = position; }
  }
  return definition;
}

/** The failure for a pool that no active source defines. */
export function poolUnavailable(pool: string): EvaluationError {
  return new EvaluationError('reference', `Resource unavailable: no active v2 source shares the pool "${pool}"`);
}

/** A member of a resource group in the character's resources map: a shared pool key, each key once. */
export interface GroupMember { group?: string; rank: number; definition: PoolDefinition }

/**
 * Every key of the character's resources map that an active source defines as a shared pool, each once, with the group its
 * definition gives. `rank` is the resource order: the position where the key was first declared (source position, then
 * declaration index).
 */
export function groupMembers(sources: readonly RuntimeSource[]): Map<string, GroupMember> {
  const members = new Map<string, GroupMember>();
  sources.forEach((source, index) => {
    if (source.inactive) return;
    poolDeclarations(source.automation).shared.forEach(({ pool }, j) => {
      const key = `${source.poolScope ?? ''}${pool}`;
      const rank = (source.poolOrder ?? index) * MAX_STATE_ITEMS + j;
      const member = members.get(key);
      if (member) { member.rank = Math.min(member.rank, rank); return; }
      const definition = poolDefinitionByKey(sources, key)!;
      members.set(key, { group: declarationsOf(definition.source.automation).resources.get(definition.resource)!.step.group, rank, definition });
    });
  });
  return members;
}
