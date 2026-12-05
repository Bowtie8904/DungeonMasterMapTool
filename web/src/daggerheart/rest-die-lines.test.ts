// A posted rest report's dice carry their report lines as data (template and values), which the host restates when a die is
// rerolled instead of matching the shown text (RestDieRerollTest on the host).
import { describe, expect, it } from 'vitest';
import { emptyCharacter } from './data';
import { sharedText } from './text-catalog';
import { reportedRestDice, resolveRest } from './rest';
import { formatText } from '../core/util/text-template';
import { REST_ALLY, restAllyContext } from '../test-support/rest';

const sheet = () => {
  const c = emptyCharacter('Mira');
  c.mancer = { done: true };
  c.level = 1;
  c.hp.slots = 6; c.hp.on = 5;
  c.stress.slots = 6; c.stress.on = 4;
  return c;
};

describe('structured rest die lines', () => {
  it('records each die\'s line as a template whose {roll} and {cleared} are the die\'s values, and shows no marks', () => {
    const c = sheet();
    const result = resolveRest(c, 'short', [{ move: 'tend' }, { move: 'stress' }], {}, () => 2);
    expect(result.lines).toEqual([sharedText('rest.line.tendSelf', { cleared: 2, dice: '1d4+1', roll: 2, bonus: '' }), sharedText('rest.line.clearStress', { cleared: 2, dice: '1d4+1', roll: 2, bonus: '' })]);
    expect(result.lines.join('')).not.toMatch(/[-]/);
    // The dice of the rest result itself are unchanged; the posted report's dice carry the lines.
    expect(result.dice!.every(die => die.text === undefined)).toBe(true);
    const dice = reportedRestDice(result)!;
    expect(dice.map(die => die.text)).toEqual([
      { template: sharedText('rest.line.tendSelf', { cleared: '{cleared}', dice: '1d4+1', roll: '{roll}', bonus: '' }), values: { roll: '2', cleared: '2' } },
      { template: sharedText('rest.line.clearStress', { cleared: '{cleared}', dice: '1d4+1', roll: '{roll}', bonus: '' }), values: { roll: '2', cleared: '2' } }]);
    for (const die of dice) expect(formatText(die.text!.template, die.text!.values)).toBe(result.lines[die.line]);
  });

  it('records a move aimed at another character for the host, whose die it does not offer for a reroll', () => {
    const c = sheet();
    const result = resolveRest(c, 'short', [{ move: 'tend', ally: REST_ALLY }], {}, () => 3, restAllyContext());
    expect(c.hp.on).toBe(5);
    const [die] = reportedRestDice(result)!;
    expect(die.text).toBeUndefined();
    const [move] = result.allyMoves!;
    expect(move).toEqual({ move: 'tend', target: REST_ALLY, line: 0, die: 0, amount: 3,
      text: { template: sharedText('rest.line.tendAlly', { ally: 'Ally', cleared: '{cleared}', dice: '1d4+1', roll: '3', bonus: '' }), values: { cleared: '3' } } });
    expect(formatText(move.text.template, move.text.values)).toBe(result.lines[0]);
  });

  it('records the "all" moves aimed at another character without a die, and fails for a character it has no copy of', () => {
    const c = sheet();
    const result = resolveRest(c, 'long', [{ move: 'tend-all', ally: REST_ALLY }, { move: 'repair-all', ally: REST_ALLY }], {}, () => 3, restAllyContext());
    expect(c.hp.on).toBe(5);
    expect(result.allyMoves!.map(move => [move.move, move.target, move.die, move.amount])).toEqual([['tend-all', REST_ALLY, undefined, undefined],
      ['repair-all', REST_ALLY, undefined, undefined]]);
    expect(result.dice).toEqual([]);
    expect(() => resolveRest(sheet(), 'short', [{ move: 'tend', ally: 'missing' }], {}, () => 3, restAllyContext()))
      .toThrow(sharedText('rest.ally.unavailable'));
  });
});
