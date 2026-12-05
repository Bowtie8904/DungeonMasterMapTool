// A posted rest report's dice carry their report lines as data (template and values), which the host restates when a die is
// rerolled instead of matching the shown text (RestDieRerollTest on the host).
import { describe, expect, it } from 'vitest';
import { emptyCharacter } from './data';
import { sharedText } from './text-catalog';
import { reportedRestDice, resolveRest } from './rest';
import { formatText } from '../core/util/text-template';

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
    const result = resolveRest(c, 'short', [{ move: 'tend' }, { move: 'stress', ally: false }], {}, () => 2);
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

  it('records an ally\'s move by the amount it shows', () => {
    const c = sheet();
    const result = resolveRest(c, 'short', [{ move: 'tend', ally: true }], {}, () => 3);
    const [die] = reportedRestDice(result)!;
    expect(die.text).toEqual({ template: sharedText('rest.line.tendAlly', { cleared: '{cleared}', dice: '1d4+1', roll: '{roll}', bonus: '' }), values: { roll: '3', cleared: '3' } });
    expect(formatText(die.text!.template, die.text!.values)).toBe(result.lines[die.line]);
  });
});
