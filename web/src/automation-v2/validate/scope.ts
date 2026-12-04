// The expression scope a rule's values are checked in: the source's declarations, the trigger's `event` and the bindings
// earlier steps add.

import { ROLL_CONTEXT } from '../expression';
import type { Rule, StateType, Step, Trigger, ValueType } from '../schema';

export interface Declarations {
  /** Local resource IDs: declared resources and pool bindings. */
  resources: Set<string>;
  /** Pool bindings by local ID. */
  bindings: Map<string, { pool: string; access: 'read' | 'write' }>;
  /** Pools this source shares through its own resources. */
  pools: Set<string>;
  counters: Set<string>;
  states: Map<string, ValueType>;
  entities: Map<string, Set<string>>;
  modes: Set<string>;
}

export function declarations(): Declarations {
  return { resources: new Set(), bindings: new Map(), pools: new Set(), counters: new Set(), states: new Map(), entities: new Map(), modes: new Set() };
}

export interface Context {
  scope: Record<string, ValueType>;
  declared: Declarations;
  trigger?: Trigger;
  inventory?: boolean;
  /** Stat names every createEntity step of the source declares; unknown inside templates. */
  stats?: ReadonlySet<string>;
  /** The source's rules, for references to another rule of the same source; unknown inside templates. */
  rules?: readonly Rule[];
}

/** Where a step stands: directly in a rule (`topLevel`) or nested, and its position among its sibling steps. */
export interface StepPlace {
  topLevel: boolean;
  siblings: readonly Step[];
  index: number;
}

export const DAMAGE_SCOPE: ValueType = { object: { amount: 'number', severity: 'number', markedHp: 'number', type: 'string' } };
/** The event scope of an `actor: "source"` end: the applying actor's host damage notification carries the severity only. */
export const SOURCE_DAMAGE_SCOPE: ValueType = { object: { damage: { object: { severity: 'number' } } } };

/**
 * The marked HP, Stress and Armor Slots and the Hope of the character as the rest started (after the previous rest's
 * locks were released), read by every rest event (`event.rest.start`).
 */
export const REST_START: ValueType = { object: { hp: 'number', stress: 'number', armor: 'number', hope: 'number' } };
export const REST_DIE: ValueType = { object: { index: 'number', expression: 'string', value: 'number' } };

export function eventScope(event: string): ValueType | undefined {
  switch (event) {
    case 'rest.started': case 'rest.completed': case 'rest.ended':
      return { object: { rest: { object: { kind: 'string', start: REST_START } } } };
    case 'rest.move': return { object: { rest: { object: { kind: 'string', move: 'string', ally: 'boolean', start: REST_START } } } };
    // A die of a posted rest report (its position on the report, dice text and value).
    case 'rest.reported': return { object: { rest: { object: { kind: 'string', die: REST_DIE } } } };
    // A mitigation's consequences also read the HP the damage would have marked without the option (v1
    // `endEffectIfNoHp`); 0 before the damage is resolved and for a negated damage.
    case 'damage.before': return { object: { damage: { object: { ...(DAMAGE_SCOPE as { object: Record<string, ValueType> }).object, markedHpWithout: 'number' } } } };
    // After the damage, also the Armor Slots the damage and its costs marked (v1 `noArmorMarked`).
    case 'damage.after': return { object: { damage: { object: { ...(DAMAGE_SCOPE as { object: Record<string, ValueType> }).object, armorMarked: 'number' } } } };
    case 'damage.dealt': return { object: { damage: { object: { amount: 'number', type: 'string' } } } };
    // `damage` tells HP marked by damage application from HP marked by any other saved sheet change, which also
    // reports the Stress that change marked.
    case 'hp.marked': return { object: { marked: { object: { count: 'number', damage: 'boolean', stress: 'number' } } } };
    case 'action.used': return { object: { action: { object: { source: 'string' } } } };
    case 'attack.made': return { object: { roll: 'roll' } };
    case 'effect.applied': case 'effect.removed':
      return { object: { effect: { object: { key: 'string', kind: 'string' } } } };
    // Why the effect expired: "duration" (a rest, scene or session ended it) or "lifecycle" (an end or while).
    case 'effect.expired': return { object: { effect: { object: { key: 'string', kind: 'string', cause: 'string' } } } };
    // Entities a summonEntities step added to one of the source's entity pools (its local resource ID and how many).
    case 'entities.summoned': return { object: { entities: { object: { resource: 'string', count: 'number' } } } };
    // The Armor Slots an Armor clear asked for and the ones it cleared (at most the marked ones).
    case 'armor.cleared': return { object: { armor: { object: { requested: 'number', cleared: 'number' } } } };
    default: return undefined;
  }
}

export function scopeFor(declared: Declarations, parameters: Record<string, ValueType>, trigger?: Trigger): Record<string, ValueType> {
  const scope: Record<string, ValueType> = {
    actor: 'actor', source: { object: { id: 'string', name: 'string', category: 'string' } },
    gm: { object: { fear: 'number' } },
    resources: { object: Object.fromEntries([...declared.resources].map(id => [id, 'number' as const])) },
    state: { object: Object.fromEntries(declared.states) },
    entities: { object: Object.fromEntries([...declared.entities.keys()].map(kind => [kind, { array: 'entity' as const, maxItems: 1000 }])) },
    modes: { object: Object.fromEntries([...declared.modes].map(group => [group, 'string' as const])) },
    character: { object: { class: 'string', subclass: 'string', ancestries: { array: 'string', maxItems: 2 }, community: 'string', ancestry: 'string', ancestryFeature: { optional: 'string' } } },
    params: { object: parameters }, results: { object: {} }, locals: { object: {} },
  };
  if (trigger?.type === 'roll') scope.event = { object: { roll: trigger.phase === 'before' ? ROLL_CONTEXT : 'roll' } };
  // A claim rule reads the inviting character as `event.claim.source`.
  if (trigger?.type === 'claim') scope.event = { object: { claim: { object: { source: 'actor' } } } };
  if (trigger?.type === 'event') {
    const event = eventScope(trigger.event);
    if (event) scope.event = event;
  }
  return scope;
}

export function fork(context: Context): Context {
  return { ...context, scope: structuredClone(context.scope) };
}

export function storable(type: StateType): ValueType {
  return typeof type === 'object' && 'array' in type ? { array: type.array, maxItems: type.maxItems } : type;
}
