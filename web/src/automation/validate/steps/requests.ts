// Validators of the steps that hand a roll to the roll owner: requestRoll, requestChatRoll and requestDamage.

import { pointer } from '../../../core/util/json';
import { reject } from '../../diagnostics';
import type { Rule, Step, ValueType } from '../../schema';
import type { Context, StepPlace } from '../scope';
import type { Checker } from '../checker';

export function checkRequestChatRoll(v: Checker, step: Extract<Step, { type: 'requestChatRoll' }>, at: string, context: Context, _place: StepPlace): void {
  if (context.trigger?.type === 'roll' && context.trigger.phase === 'before')
    reject(at, 'context', 'requestChatRoll cannot run in a before-roll rule');
  v.value(step.count, `${at}/count`, context, 'number');
  if (step.base) v.value(step.base.value, `${at}/base/value`, context, 'number');
  if (step.sides !== undefined && (!Number.isInteger(step.sides) || step.sides < 2 || step.sides > 1000))
    reject(`${at}/sides`, 'bounds', 'sides must be a whole number from 2 to 1000');
  if (step.keep !== undefined && (step.sides === undefined || !Number.isInteger(step.keep) || step.keep < 1 || step.keep > 1000))
    reject(`${at}/keep`, 'bounds', 'keep requires sides and must be a whole number from 1 to 1000');
  if (step.minimumCount !== undefined && (!Number.isInteger(step.minimumCount) || step.minimumCount < 0 || step.minimumCount > 1000))
    reject(`${at}/minimumCount`, 'bounds', 'minimumCount must be a whole number from 0 to 1000');
  if (step.damage !== undefined && step.damage !== 'magic' && step.damage !== 'physical')
    reject(`${at}/damage`, 'value', 'damage must be magic or physical');
  if (step.bonus !== undefined) v.value(step.bonus, `${at}/bonus`, context, 'number');
  if (step.spent !== undefined && (typeof step.spent !== 'string' || !step.spent.trim()))
    reject(`${at}/spent`, 'value', 'spent must be a nonblank label');
  if (step.spentOne !== undefined && step.spent === undefined)
    reject(`${at}/spentOne`, 'value', 'spentOne requires spent');
  // A resource (`spent`) or damage roll is a plain pool of dice plus an optional flat bonus (damage alone is a
  // damage roll of a feature).
  if ((step.spent !== undefined || step.damage !== undefined) && step.sides === undefined)
    reject(`${at}/sides`, 'value', 'A spent or damage roll requires sides');
  if ((step.spent !== undefined || step.damage !== undefined) && (step.keep !== undefined || step.base !== undefined))
    reject(`${at}/${step.keep !== undefined ? 'keep' : 'base'}`, 'value', 'A spent or damage roll cannot keep dice or add a base');
  if (step.spent === undefined && step.damage === undefined && step.bonus !== undefined)
    reject(`${at}/bonus`, 'value', 'bonus requires spent or damage');
  if (typeof step.bonus === 'number' && step.bonus < 0)
    reject(`${at}/bonus`, 'bounds', 'bonus cannot be negative');
  // Damage every player can take: a feature's own damage roll, not a paid or host-posted one.
  for (const field of ['takeDamage', 'direct'] as const)
    if (step[field] !== undefined && (step.damage === undefined || step.spent !== undefined || step.host))
      reject(`${at}/${field}`, 'value', `${field} requires damage and neither spent nor host`);
  // A host-posted roll is rolled and posted by the host with an action's commit.
  if (step.host) {
    if (context.trigger?.type !== 'action') reject(`${at}/host`, 'context', 'A host-posted chat roll runs only in an action rule');
    const extra = (['spent', 'base', 'keep', 'minimumCount', 'action'] as const).find(field => step[field] !== undefined);
    if (extra) reject(`${at}/${extra}`, 'value', 'A host-posted chat roll takes only a label, dice, a bonus, a damage type and a consequence');
    if (step.sides === undefined) reject(`${at}/sides`, 'value', 'A host-posted chat roll requires sides');
  }
  // `values` fill the consequence's other placeholders when the step runs; `{result}` is the host's roll total (and, for
  // a host-posted roll, `{fear}` the GM's Fear after the commit).
  if (step.values !== undefined && Object.hasOwn(step.values, 'result'))
    reject(pointer(`${at}/values`, 'result'), 'value', 'The consequence placeholder {result} is the roll total; it cannot be a value');
  if (step.host && step.values !== undefined && Object.hasOwn(step.values, 'fear'))
    reject(pointer(`${at}/values`, 'fear'), 'value', 'The consequence placeholder {fear} is the GM\'s Fear after the commit; it cannot be a value');
  if (step.values !== undefined && step.consequence === undefined)
    reject(`${at}/values`, 'value', 'values fill the placeholders of a consequence');
  {
    const hostText = step.consequence === undefined ? '' : step.consequence.replaceAll('{result}', '');
    const own = step.host ? hostText.replaceAll('{fear}', '') : hostText;
    if (step.consequence !== undefined && step.values === undefined && /[{}]/.test(own))
      reject(`${at}/consequence`, 'value', step.host ? 'A host-posted consequence can only contain the {result} and {fear} placeholders'
        : 'A consequence can only contain the {result} placeholder');
    if (step.consequence !== undefined && step.values !== undefined) v.substitutions(step.values, own, `${at}/consequence`, at, context);
  }
}

export function checkRequestDamage(v: Checker, step: Extract<Step, { type: 'requestDamage' }>, at: string, context: Context, _place: StepPlace): void {
  if (context.trigger?.type === 'roll' && context.trigger.phase === 'before')
    reject(at, 'context', 'requestDamage cannot run in a before-roll rule');
  if (step.critical !== undefined) v.value(step.critical, `${at}/critical`, context, 'boolean');
  // The weapon form rolls the damage of the weapon of the roll an after-roll rule reacts to.
  if (step.weapon !== undefined) {
    if (context.trigger?.type !== 'roll' || context.trigger.phase !== 'after')
      reject(`${at}/weapon`, 'context', 'The weapon of the event roll is only known in an after-roll rule');
    const field = (['dice', 'damageType', 'fixed', 'extraDice', 'spellcastCount', 'spell'] as const).find(key => step[key] !== undefined);
    if (field) reject(`${at}/${field}`, 'value', `The weapon's own damage replaces ${field}; remove it`);
    return;
  }
  if (step.halfProficiency !== undefined) reject(`${at}/halfProficiency`, 'value', 'halfProficiency requires weapon');
  if (step.dice === undefined) reject(`${at}/dice`, 'value', 'requestDamage requires dice or weapon');
  const { count, sides, bonus } = step.dice;
  // The dice count may be an expression (a source resource); the sides and bonus are literal.
  if (typeof count === 'number' ? !Number.isInteger(count) || count < 0 || count > 1000 : false)
    reject(`${at}/dice`, 'bounds', 'requestDamage dice must be literal whole numbers: 0-1000 dice, 2-1000 sides and a bonus within 1000');
  if (typeof count !== 'number') v.value(count, `${at}/dice/count`, context, 'number');
  if (typeof sides !== 'number' || !Number.isInteger(sides) || sides < 2 || sides > 1000
      || bonus !== undefined && (typeof bonus !== 'number' || !Number.isInteger(bonus) || Math.abs(bonus) > 1000))
    reject(`${at}/dice`, 'bounds', 'requestDamage dice must be literal whole numbers: 0-1000 dice, 2-1000 sides and a bonus within 1000');
}

export function checkRequestRoll(v: Checker, step: Extract<Step, { type: 'requestRoll' }>, at: string, context: Context, _place: StepPlace): ValueType | undefined {
  // A requested roll is paid before it is posted (the commit prefix of a sheet action); roll options and after-roll
  // triggers commit with or after another roll, so they request none.
  if (context.trigger && context.trigger.type !== 'action')
    reject(at, 'context', 'requestRoll can only run in an action rule');
  if (typeof step.trait === 'object') v.value(step.trait, `${at}/trait`, context, 'string');
  if (step.difficulty !== undefined) v.value(step.difficulty, `${at}/difficulty`, context, 'number');
  // The numbers the posted roll carries for after-roll rules (`rollRecord`).
  for (const [name, value] of Object.entries(step.record ?? {})) v.value(value, `${pointer(`${at}/record`, name)}`, context, 'number');
  if (step.weaponEffect !== undefined && step.weapon === undefined)
    reject(`${at}/weaponEffect`, 'value', 'weaponEffect requires weapon');
  if (step.weapon !== undefined) {
    // The weapon is the damage of another action rule of the same source, or (`weaponEffect`) of an
    // action rule of the effect a top-level applyEffect step of this rule applies; a template has no source rules.
    if (!context.rules) reject(`${at}/weapon`, 'context', 'A requested roll in a template cannot name a weapon rule of its source');
    let rules: readonly Rule[] = context.rules;
    if (step.weaponEffect !== undefined) {
      const owner = context.rules.find(rule => rule.steps.includes(step));
      const applied = owner?.steps.find((item): item is Extract<Step, { type: 'applyEffect' }> =>
        item.type === 'applyEffect' && item.effect.key === step.weaponEffect);
      if (!applied) reject(`${at}/weaponEffect`, 'reference', `No top-level applyEffect step of this rule applies the effect "${step.weaponEffect}"`);
      rules = applied.effect.automation?.rules ?? [];
    }
    const target = rules.find(rule => rule.id === step.weapon);
    if (!target) reject(`${at}/weapon`, 'reference', `Unknown rule "${step.weapon}"`);
    if (target.trigger.type !== 'action'
        || !target.steps.some(item => item.type === 'requestDamage' && typeof item.dice?.count === 'number'))
      reject(`${at}/weapon`, 'reference', `Rule "${step.weapon}" must be an action rule with a top-level requestDamage of literal dice`);
  }
  return 'roll';
}
