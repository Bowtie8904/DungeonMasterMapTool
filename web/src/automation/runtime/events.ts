// The typed `event` scope of a rule and which roll triggers apply to a roll.

import { ActorRef, adapt, checkRollContext, checkRollData, EvaluationError, record, RollRef, rollContextRecord, type RollContextData, type RuntimeValue } from '../evaluate';
import type { Rule, Trigger, ValueType } from '../schema';
import { eventScope } from '../validate';
import type { RuntimeSource, RuntimeEvent } from './context';

/** Converts event JSON to typed runtime values, rejecting missing, extra or mistyped fields. */
export function fromJson(value: unknown, type: ValueType, where: string): RuntimeValue {
  if (type === 'roll') return new RollRef('event-roll', checkRollData(value, where));
  if (typeof type === 'object' && 'object' in type) {
    if (typeof value !== 'object' || value === null || Array.isArray(value)) throw new EvaluationError('value', `${where}: expected an object`);
    const fields = value as Record<string, unknown>;
    const extra = Object.keys(fields).find(key => !Object.hasOwn(type.object, key));
    if (extra !== undefined) throw new EvaluationError('value', `${where}: unknown field "${extra}"`);
    return record(Object.fromEntries(Object.entries(type.object).map(([key, child]) => {
      if (!Object.hasOwn(fields, key)) throw new EvaluationError('value', `${where}: missing field "${key}"`);
      return [key, fromJson(fields[key], child, `${where}.${key}`)];
    })));
  }
  return adapt(value as RuntimeValue, type, where);
}

/** The typed `event` scope of a rule, or undefined when the trigger has none. */
export function eventValue(trigger: Trigger, event: RuntimeEvent | undefined): RuntimeValue | undefined {
  if (trigger.type === 'roll') {
    if (!event || !Object.hasOwn(event, 'roll')) throw new EvaluationError('value', 'Roll rules require event data {roll}');
    const extra = Object.keys(event).find(key => key !== 'roll');
    if (extra !== undefined) throw new EvaluationError('value', `Event: unknown field "${extra}"`);
    return record({ roll: trigger.phase === 'before' ? rollContextRecord(checkRollContext(event.roll, 'event.roll'))
      : new RollRef('event-roll', checkRollData(event.roll, 'event.roll')) });
  }
  // A claim rule reads the inviting character (`event.claim.source`) when the claimant's sheet names it; no event data
  // leaves the scope without `event`, so a rule that reads it fails with a reference error.
  if (trigger.type === 'claim' && event !== undefined) {
    const extra = Object.keys(event).find(key => key !== 'source');
    if (extra !== undefined) throw new EvaluationError('value', `Event: unknown field "${extra}"`);
    if (typeof event.source !== 'string' || !event.source) throw new EvaluationError('value', 'Event: claim source must be an actor ID');
    return record({ claim: record({ source: new ActorRef(event.source) }) });
  }
  const type = trigger.type === 'event' ? eventScope(trigger.event) : undefined;
  if (!type) {
    if (event !== undefined && Object.keys(event).length)
      throw new EvaluationError('value', `This ${trigger.type === 'event' ? `"${trigger.event}" event` : `${trigger.type} rule`} takes no event data`);
    return undefined;
  }
  return fromJson(event ?? {}, type, 'event');
}

export interface RollMeta {
  /** Actor who makes the roll. */
  actor: string;
  /** Weapon used, when the roll is a weapon attack or weapon damage roll. */
  weapon?: { slot: 'primary' | 'secondary'; source?: string; classifiers?: readonly string[] };
  /**
   * The roll was posted by another player than the one the holder belongs to (audience `otherPlayer`). The sheet sets it
   * from the message's `fromId` and the viewing player; absent, no `otherPlayer` rule matches.
   */
  otherPlayer?: boolean;
}

/** Whether a roll trigger applies to a roll made by `meta.actor`, for a source held by `holder`. */
export function rollMatches(trigger: Trigger, roll: Pick<RollContextData, 'kind' | 'tags'>, meta: RollMeta, holder: string, sourceKey: string): boolean {
  if (trigger.type !== 'roll') return false;
  const tags = roll.tags;
  const on = trigger.on;
  const target = on === 'any' ? true
    : on === 'duality' ? roll.kind === 'action' || roll.kind === 'reaction'
    : on === 'trait' ? tags.some(tag => tag.startsWith('trait:'))
    : on === 'action' || on === 'reaction' || on === 'damage' ? roll.kind === on
    : on === 'attack' || on === 'spellcast' ? tags.includes(on)
    : on.startsWith('source:') ? tags.includes(on.slice('source:'.length)) || tags.includes(on)
    : tags.includes(on);
  if (!target) return false;
  const audience = trigger.audience ?? 'self';
  if (audience === 'self' && meta.actor !== holder || audience === 'ally' && meta.actor === holder) return false;
  if (audience === 'otherPlayer' && (meta.actor === holder || meta.otherPlayer !== true)) return false;
  // Any one of the trigger's classifiers on the roll's own weapon (`RollIdentity.classifiersMatch` on the host).
  const classifiers = trigger.weaponClassifiers;
  if (classifiers && !classifiers.some(id => meta.weapon?.classifiers?.includes(id))) return false;
  switch (trigger.scope ?? 'any') {
    case 'any': return true;
    case 'anyWeapon': return meta.weapon !== undefined;
    case 'primaryWeapon': return meta.weapon?.slot === 'primary';
    case 'secondaryWeapon': return meta.weapon?.slot === 'secondary';
    case 'sourceWeapon': return meta.weapon?.source === sourceKey;
  }
}

/** Rules of a source triggered by a core event. */
export function eventRules(source: RuntimeSource, event: string): Rule[] {
  return source.automation.rules.filter(rule => rule.trigger.type === 'event' && rule.trigger.event === event);
}
