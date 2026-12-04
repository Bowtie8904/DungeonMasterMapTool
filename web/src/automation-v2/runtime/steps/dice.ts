// Step handlers that roll or change dice: roll, damageDice, chatRoll, damageRoll, table, editDice, repostRoll and
// rerollRestDie.

import { formatText } from '../../../core/util/text-template';
import { dieRecord, isRecord, NO_ROLL_IDENTITY, RollRef, toJson, type RollDie } from '../../evaluate';
import type { Dice, Step } from '../../schema';
import { stepText } from '../../required-texts';
import { MAX_DICE, MAX_SIDES, type Frame, type Operation, child } from '../context';
import type { Execution } from '../execution';

/** Uniform integer in 1..sides from the platform CSPRNG (rejection sampling, no modulo bias). */
export function cryptoDie(sides: number): number {
  const limit = Math.floor(0x100000000 / sides) * sides;
  const buffer = new Uint32Array(1);
  for (;;) {
    globalThis.crypto.getRandomValues(buffer);
    if (buffer[0] < limit) return (buffer[0] % sides) + 1;
  }
}

/**
 * A roll value of plain dice (the `roll` step's result): the faces of `sides`-sided dice rolled for `sourceName`. The
 * damage resolution binds the dice it counted for a mitigation (`damageDice.as`) the same way.
 */
export function plainRoll(id: string, faces: readonly number[], sides: number, sourceName: string, kind = 'plain', pool = 'dice',
  bonus = 0): RollRef {
  const dice: RollDie[] = faces.map(face => ({ face, sides, kept: true, source: sourceName, pool }));
  const total = dice.reduce((sum, die) => sum + die.face, bonus);
  return new RollRef(id, { kind, tags: kind === 'damage' ? ['damage'] : [], weapon: false, magic: false,
    ...NO_ROLL_IDENTITY, total,
    hasDuality: false, hope: 0, fear: 0, critical: false, outcome: '', successKnown: false, success: false, difficulty: 0, dice });
}

export function rollDice(ex: Execution, frame: Frame, dice: Dice, path: string, kind: string, pool: string, multiplier = 1): RollRef {
  const count = ex.integer(frame, dice.count, `${path}/count`, 0, MAX_DICE) * multiplier;
  if (!Number.isInteger(count) || count < 0 || count > MAX_DICE)
    ex.fail(frame, `${path}/count`, 'limit', `A roll uses at most ${MAX_DICE} dice, got ${count}`);
  const sides = ex.integer(frame, dice.sides, `${path}/sides`, 2, MAX_SIDES);
  const bonus = dice.bonus === undefined ? 0 : ex.number(frame, dice.bonus, `${path}/bonus`);
  const faces = Array.from({ length: count }, () => ex.die(frame, sides, path));
  return plainRoll(ex.nextRoll(), faces, sides, frame.source.name, kind, pool, bonus);
}

export function rollStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'roll' }>, path: string): RollRef {
  const roll = rollDice(ex, frame, step.dice, `${path}/dice`, 'plain', 'dice');
  ex.emit({ type: 'roll', ...step.label !== undefined && { label: step.label }, roll: toJson(roll) });
  return roll;
}

/** Read by the code-owned damage resolution as a declaration; a run rolls it like a plain roll. */
export function damageDiceStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'damageDice' }>, path: string): RollRef {
  const roll = rollDice(ex, frame, step.dice, `${path}/dice`, 'plain', 'dice');
  ex.emit({ type: 'damageDice', source: frame.source.key, ...step.success !== undefined && { success: step.success },
    ...step.each !== undefined && { each: step.each }, roll: toJson(roll) } as unknown as Operation);
  return roll;
}

export function chatRollStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'chatRoll' }>, path: string): number {
  const roll = rollDice(ex, frame, step.dice, `${path}/dice`, 'plain', 'dice');
  ex.emit({ type: 'chatRoll', label: step.label, roll: toJson(roll) });
  return roll.data.total;
}

export function damageRollStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'damageRoll' }>, path: string): RollRef {
  const proficiency = step.proficiency ? ex.actorSnapshot(frame, ex.ctx.actor, path).stats.proficiency : 1;
  const roll = rollDice(ex, frame, step.dice, `${path}/dice`, 'damage', 'damage', proficiency);
  ex.emit({ type: 'damageRoll', ...step.damageType !== undefined && { damageType: step.damageType }, roll: toJson(roll) });
  return roll;
}

export async function tableStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'table' }>, path: string): Promise<number> {
  const roll = rollDice(ex, frame, step.dice, `${path}/dice`, 'plain', 'dice');
  const total = roll.data.total;
  const index = step.outcomes.findIndex(outcome => total >= outcome.min && total <= (outcome.max ?? outcome.min));
  if (index < 0) ex.fail(frame, `${path}/outcomes`, 'table', `No table outcome covers the result ${total}`);
  const outcome = step.outcomes[index];
  ex.emit({ type: 'table', roll: toJson(roll), outcome: index, text: outcome.text });
  if (outcome.steps) await ex.steps(child(frame), outcome.steps, `${path}/outcomes/${index}/steps`);
  return total;
}

/**
 * An edit of the posted roll: the run selects the dice, and the host rolls and applies the change when the batch commits
 * (see "Posted-roll changes" in the schema reference). The run never learns the new faces, so the step binds no result.
 */
export function postedEdit(ex: Execution, frame: Frame, step: Extract<Step, { type: 'editDice' }>, path: string, roll: RollRef): undefined {
  if (step.as !== undefined)
    ex.fail(frame, `${path}/as`, 'unsupported', 'The host applies dice edits of the posted roll, so their result is not available to later steps');
  if (step.operation === 'remove') ex.fail(frame, `${path}/operation`, 'unsupported', 'Dice cannot be removed from a posted roll');
  const dice: number[] = [];
  const values: number[] = [];
  roll.data.dice.forEach((die, i) => {
    const scoped = child(frame, { die: dieRecord(die, i) });
    scoped.depth = frame.depth;
    if (!ex.boolean(scoped, step.where, `${path}/where`)) return;
    if (die.pool === 'hope' || die.pool === 'fear')
      ex.fail(frame, `${path}/where`, 'dice', `Die ${i} is the ${die.pool === 'hope' ? 'Hope' : 'Fear'} die; edit Duality dice with dualityDice`);
    // The host edits only the dice v1 lets a player pick: no Combo Strike dice and no subtracted (disadvantage) dice, unless
    // the edit may change any die (`anyPool`: v1's luck charm).
    if (die.pool === 'combo' && !step.anyPool) ex.fail(frame, `${path}/where`, 'dice', 'Combo Dice cannot be modified.');
    if (die.pool === 'subtracted' && !step.anyPool)
      ex.fail(frame, `${path}/where`, 'dice', `Die ${i} is subtracted from the roll and cannot be edited`);
    // A die a feature maximized has no rolled face to edit (not even with anyPool).
    if (die.pool === 'maximized') ex.fail(frame, `${path}/where`, 'dice', `Die ${i} was maximized instead of rolled and cannot be edited`);
    dice.push(i);
    if (step.operation === 'set') {
      if (step.value === undefined) ex.fail(frame, `${path}/value`, 'value', 'Setting a die requires a value');
      values.push(ex.integer(scoped, step.value, `${path}/value`, 1, die.sides));
    }
  });
  // Code `nodice`: an after-roll rule with nothing to edit is left off the chat card.
  if (!dice.length) ex.fail(frame, `${path}/where`, 'nodice', 'No die of the posted roll matches this edit');
  // v1 doubles exactly one damage die; the host does the same.
  if (step.operation === 'double' && dice.length !== 1)
    ex.fail(frame, `${path}/where`, 'dice', `Doubling edits exactly one die of the posted roll; this edit selects ${dice.length}`);
  ex.emit({ type: 'editDice', source: frame.source.key, from: roll.id, operation: step.operation, dice,
    ...step.operation === 'set' && { values }, ...step.anyPool && { anyPool: true } });
  return undefined;
}

export async function editDiceStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'editDice' }>, path: string): Promise<RollRef | undefined> {
  const roll = ex.value(frame, step.roll, `${path}/roll`, 'roll') as RollRef;
  if (roll.id === 'event-roll' && frame.template !== undefined)
    ex.fail(frame, path, 'unsupported', 'The host applies dice edits of the roll in chat only from a rule\'s own steps, not from a template');
  if (roll.id === 'event-roll' && frame.trigger?.type === 'roll' && frame.trigger.phase === 'after')
    return postedEdit(ex, frame, step, path, roll);
  const before = roll.data;
  const dice = before.dice.map((die, i) => {
    const scoped = child(frame, { die: dieRecord(die, i) });
    scoped.depth = frame.depth;
    if (!ex.boolean(scoped, step.where, `${path}/where`)) return die;
    if (die.pool === 'hope' || die.pool === 'fear')
      ex.fail(frame, `${path}/where`, 'dice', `Die ${i} is the ${die.pool === 'hope' ? 'Hope' : 'Fear'} die; edit Duality dice with dualityDice`);
    switch (step.operation) {
      case 'reroll': return { ...die, face: ex.die(frame, die.sides, path) };
      case 'double': return { ...die, face: die.face * 2 };
      case 'remove': return { ...die, kept: false };
      case 'set': {
        if (step.value === undefined) return ex.fail(frame, `${path}/value`, 'value', 'Setting a die requires a value');
        return { ...die, face: ex.integer(scoped, step.value, `${path}/value`, 1, die.sides) };
      }
      default: return ex.fail(frame, `${path}/operation`, 'unsupported', `Unsupported dice operation "${String(step.operation)}"`);
    }
  });
  const kept = (list: readonly RollDie[]) => list.reduce((sum, die) => sum + (die.kept ? die.face : 0), 0);
  const total = before.total - kept(before.dice) + kept(dice);
  const edited = new RollRef(ex.nextRoll(), { ...before, tags: [...before.tags], dice, total });
  ex.emit({ type: 'editDice', operation: step.operation, from: roll.id, roll: toJson(edited) });
  return edited;
}

/**
 * The player picks `count` of the event roll's dice that `where` selects (kept dice only), and
 * the host posts the roll again as a new roll without them once the run commits. No face is rolled, so the run knows the
 * result: it binds the number of selected dice that remain. At least one must remain.
 */
export async function repostRollStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'repostRoll' }>, path: string): Promise<number> {
  const roll = ex.eventRoll(frame);
  if (!roll || roll.id !== 'event-roll' || frame.trigger?.type !== 'roll' || frame.trigger.phase !== 'after')
    return ex.fail(frame, path, 'context', 'repostRoll needs the roll in chat an after-roll rule reacts to');
  if (frame.template !== undefined)
    ex.fail(frame, path, 'unsupported', 'The host posts a roll in chat again only from a rule\'s own steps, not from a template');
  if (roll.data.hasDuality) ex.fail(frame, path, 'unsupported', 'A roll with Duality dice cannot be posted again without some of its dice');
  const eligible: number[] = [];
  roll.data.dice.forEach((die, i) => {
    const scoped = child(frame, { die: dieRecord(die, i) });
    scoped.depth = frame.depth;
    if (!ex.boolean(scoped, step.where, `${path}/where`)) return;
    // Only dice that count toward the total and that v1 lets a player pick: no Combo Strike or subtracted dice.
    if (die.pool === 'combo') ex.fail(frame, `${path}/where`, 'dice', 'Combo Dice cannot be removed.');
    if (die.pool === 'subtracted') ex.fail(frame, `${path}/where`, 'dice', `Die ${i} is subtracted from the roll and cannot be removed`);
    if (!die.kept) ex.fail(frame, `${path}/where`, 'dice', `Die ${i} does not count toward the roll and cannot be removed`);
    eligible.push(i);
  });
  if (eligible.length <= step.count)
    ex.fail(frame, `${path}/where`, 'unavailable', formatText(stepText(step, 'unavailable'), { source: frame.source.name }));
  const options = eligible.map(i => ({ id: String(i), label: `Die ${i + 1}: ${roll.data.dice[i].face}` }));
  const answer = await ex.answer(path, ex.provider(frame, 'choose', path)({ prompt: step.prompt, options, min: step.count, max: step.count }));
  const dice = ex.selection(frame, answer, options.map(option => option.id), step.count, step.count, path).map(Number).sort((a, b) => a - b);
  ex.emit({ type: 'repostRoll', source: frame.source.key, from: roll.id, dice, ...step.label !== undefined && { label: step.label },
    ...step.consequence !== undefined && { consequence: step.consequence } });
  return eligible.length - step.count;
}

/**
 * Rolls the rest report's die (`event.rest.die`, a dice text `NdS` with an optional `+N` or `-N`) again
 * and keeps the higher total. The sheet rolls it, as every v2 die; the host applies the kept value to the stored report and the
 * track the die cleared when the run commits, and refuses a die already rerolled or no longer showing `previous` (409).
 */
export async function rerollRestDieStep(ex: Execution, frame: Frame, _step: Extract<Step, { type: 'rerollRestDie' }>, path: string): Promise<undefined> {
  const event = frame.event;
  const rest = event !== undefined && isRecord(event) ? event.rest : undefined;
  const die = rest !== undefined && isRecord(rest) ? rest.die : undefined;
  if (die === undefined || !isRecord(die)) return ex.fail(frame, path, 'context', 'rerollRestDie needs the rest report die of its event');
  const expression = String(die.expression);
  const match = /^(\d*)d(\d+)(?:([+-])(\d+))?$/i.exec(expression.replace(/\s/g, ''));
  const count = match ? Number(match[1] || 1) : 0;
  const sides = match ? Number(match[2]) : 0;
  if (!match || count < 1 || count > 100 || sides < 2 || sides > 1000)
    ex.fail(frame, path, 'value', `A rest die is 1-100 dice of 2-1000 sides, not "${expression}"`);
  const bonus = match![3] === undefined ? 0 : Number(`${match![3]}${match![4]}`);
  const faces = Array.from({ length: count }, () => (ex.ctx.rollDie ?? cryptoDie)(sides));
  const rolled = faces.reduce((sum, face) => sum + face, bonus);
  const previous = Number(die.value);
  ex.emit({ type: 'rerollRestDie', source: frame.source.key, die: Number(die.index), expression, previous, rolled,
    kept: Math.max(previous, rolled) });
  return undefined;
}
