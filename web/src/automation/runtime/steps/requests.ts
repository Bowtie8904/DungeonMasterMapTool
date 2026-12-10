// Step handlers that hand a roll to the roll owner: requestRoll, requestChatRoll and requestDamage.

import { checkRollData, RollRef, toJson } from '../../evaluate';
import type { Step } from '../../schema';
import { SUMMON_REQUESTED_ROLL } from '../../validate';
import { stepText } from '../../required-texts';
import type { ChatRollRequest, DamageRequest, RollRequest, Frame } from '../context';
import type { Execution } from '../execution';
import { fillTemplate } from './report';

export async function requestRollStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'requestRoll' }>, path: string): Promise<RollRef> {
  const trait = step.trait === undefined ? undefined
    : typeof step.trait === 'string' ? step.trait : ex.value(frame, step.trait, `${path}/trait`, 'string') as string;
  const difficulty = step.difficulty === undefined ? undefined : ex.number(frame, step.difficulty, `${path}/difficulty`);
  // The numbers the posted roll carries by name (`v2record:` tags), read by after-roll rules with `rollRecord`.
  let record: Record<string, number> | undefined;
  for (const [name, value] of Object.entries(step.record ?? {})) {
    const n = ex.number(frame, value, `${path}/record/${name}`);
    if (!Number.isInteger(n) || n < 0 || n > 1000000) ex.fail(frame, `${path}/record/${name}`, 'value', `A roll record is a whole number from 0 to 1000000, not ${n}`);
    (record ??= {})[name] = n;
  }
  const request: RollRequest = { ...trait !== undefined && { trait }, ...record && { record },
    origin: { source: frame.source.key, ...frame.rule && { rule: frame.rule }, ...step.action && { action: step.action } },
    attack: step.attack === true, reaction: step.reaction === true, ...difficulty !== undefined && { difficulty },
    ...step.weapon !== undefined && { weapon: step.weapon }, ...step.weaponEffect !== undefined && { weaponEffect: step.weaponEffect } };
  const blocker = ex.ctx.rollAvailability?.(request);
  if (blocker) ex.fail(frame, path, 'unavailable', blocker);
  if (ex.segment) ex.fail(frame, path, 'context', SUMMON_REQUESTED_ROLL);
  ex.requestedRoll = true;
  const nested = ex.nested();
  const answer = await ex.answer(path, nested.during(() => ex.provider(frame, 'requestRoll', path)(request, nested.handle)));
  const roll = ex.at(frame, path, () => checkRollData(answer, 'Requested roll'));
  const ref = new RollRef(ex.nextRoll(), roll);
  ex.emit({ type: 'requestRoll', roll: toJson(ref) });
  return ref;
}

export async function requestChatRollStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'requestChatRoll' }>, path: string): Promise<undefined> {
  const count = ex.number(frame, step.count, `${path}/count`);
  if (!Number.isInteger(count) || count < 0 || count > 1000) ex.fail(frame, `${path}/count`, 'value', 'The dice count must be a whole number from 0 to 1000');
  if (step.minimumCount !== undefined && count < step.minimumCount)
    ex.fail(frame, `${path}/count`, 'unavailable', stepText(step, 'unavailable'));
  const base = step.base && { label: step.base.label, value: ex.number(frame, step.base.value, `${path}/base/value`) };
  if (base && !Number.isInteger(base.value)) ex.fail(frame, `${path}/base/value`, 'value', 'The base must be a whole number');
  const bonus = step.bonus === undefined ? undefined : ex.number(frame, step.bonus, `${path}/bonus`);
  if (bonus !== undefined && (!Number.isInteger(bonus) || bonus < 0)) ex.fail(frame, `${path}/bonus`, 'value', 'The bonus must be a whole number of at least 0');
  // The consequence's own placeholders are filled now; `{result}` is left for the host, which knows the total.
  const consequence = step.consequence === undefined ? undefined : step.values === undefined ? step.consequence
    : fillTemplate(ex, frame, step.consequence, step.values, path, 'consequence', step.host ? ['result', 'fear'] : ['result']).slice(0, 1000);
  // The host rolls and posts it with the run's commit (in its transaction), so nothing is posted before the host applies it.
  if (step.host) {
    if (count < 1) ex.fail(frame, `${path}/count`, 'value', 'A host-posted roll needs at least one die');
    ex.emit({ type: 'hostRoll', source: frame.source.key, label: step.label, count, sides: step.sides!,
      ...bonus !== undefined && bonus > 0 && { bonus }, ...step.damage !== undefined && { damage: step.damage },
      ...consequence !== undefined && { consequence } });
    return undefined;
  }
  const request: ChatRollRequest = { label: step.label, count, ...step.sides !== undefined && { sides: step.sides },
    ...step.keep !== undefined && { keep: step.keep }, ...base && { base },
    ...step.damage !== undefined && { damage: step.damage }, ...bonus !== undefined && { bonus },
    ...step.spent !== undefined && { spent: step.spent }, ...step.spentOne !== undefined && { spentOne: step.spentOne },
    ...step.takeDamage && { takeDamage: true }, ...step.direct && { direct: true },
    ...consequence !== undefined && { consequence }, ...step.action !== undefined && { action: step.action },
    origin: { source: frame.source.key, ...frame.rule && { rule: frame.rule } } };
  const answer = await ex.answer(path, ex.provider(frame, 'requestChatRoll', path)(request));
  if (answer !== true) ex.fail(frame, path, 'interaction', 'The roll was not sent');
  ex.emit({ type: 'requestChatRoll', label: step.label, count, ...step.sides !== undefined && { sides: step.sides },
    ...step.keep !== undefined && { keep: step.keep }, ...base && { base },
    ...step.damage !== undefined && { damage: step.damage }, ...bonus !== undefined && { bonus },
    ...step.spent !== undefined && { spent: step.spent },
    ...consequence !== undefined && { consequence }, ...step.action !== undefined && { action: step.action } });
  return undefined;
}

export async function requestDamageStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'requestDamage' }>, path: string): Promise<undefined> {
  const critical = step.critical === undefined ? undefined : ex.boolean(frame, step.critical, `${path}/critical`);
  const origin = { source: frame.source.key, ...frame.rule && { rule: frame.rule } };
  let request: DamageRequest;
  if (step.weapon !== undefined) {
    // The damage of the posted roll's weapon ; its Fear die initializes options that read the attack's Fear.
    const roll = ex.eventRoll(frame)?.data;
    if (!roll?.weapon || !roll.weaponName) ex.fail(frame, `${path}/weapon`, 'unavailable', 'The roll has no weapon to roll damage for');
    request = { weapon: roll.weaponName, ...roll.hasDuality && { attackFear: roll.fear },
      ...step.halfProficiency && { halfProficiency: true }, ...critical !== undefined && { critical }, origin };
  } else {
    const dice = step.dice!;
    const { sides, bonus } = dice;
    const count = ex.number(frame, dice.count, `${path}/dice/count`);
    if (!Number.isInteger(count) || count < 0 || count > 1000) ex.fail(frame, `${path}/dice/count`, 'value', 'The dice count must be a whole number from 0 to 1000');
    if (typeof sides !== 'number' || bonus !== undefined && typeof bonus !== 'number')
      ex.fail(frame, `${path}/dice`, 'value', 'The damage dice must be literal numbers');
    request = { dice: { count, sides, ...bonus !== undefined && { bonus } },
      ...step.damageType !== undefined && { damageType: step.damageType },
      ...step.fixed !== undefined && { fixed: step.fixed }, ...step.extraDice !== undefined && { extraDice: step.extraDice },
      ...step.spellcastCount !== undefined && { spellcastCount: step.spellcastCount },
      ...critical !== undefined && { critical }, ...step.spell && { spell: true }, origin };
  }
  const nested = ex.nested();
  const answer = await ex.answer(path, nested.during(() => ex.provider(frame, 'requestDamage', path)(request, nested.handle)));
  if (answer !== true) ex.fail(frame, path, 'interaction', 'The damage roll was not sent');
  const { origin: _origin, ...fields } = request;
  ex.emit({ type: 'requestDamage', ...fields });
  return undefined;
}
