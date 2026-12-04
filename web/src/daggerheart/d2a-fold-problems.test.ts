// Carried from O2: the fold of v2 passive roll modifiers into roll bonuses reports invalid dice and non-numeric values
// as problems, never as a silent zero.
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from './automation-state';
import { emptyCharacter } from './data';
import { rollBonus } from './engine';
import { withTexts } from '../automation-v2/test-texts';
import type { Automation } from '../automation-v2/v1-types';

function bonusWith(step: Record<string, unknown>) {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  const automation = { rules: [{ id: 'odd', trigger: { type: 'roll', phase: 'before', on: 'damage', activation: 'automatic' },
    steps: [step] }] } as unknown as Automation;
  c.features = [{ source: 'Class', name: 'Odd Modifier', text: '', automation: withTexts(automation, 'Odd Modifier', 'Class') }];
  expect(syncAutomationState(c)).toBeUndefined();
  return rollBonus(c, ['damage']);
}

describe('v2 passive roll modifier fold problems (O2 carried item)', () => {
  it('counts a valid flat value and valid dice with no problem', () => {
    const bonus = bonusWith({ type: 'rollModifier', value: 2, dice: { count: 1, sides: 6 } });
    expect(bonus.problems).toBeUndefined();
    expect(bonus.value).toBe(2);
    expect(bonus.dice).toEqual(['1d6']);
  });

  it.each([
    ['zero sides', { count: 1, sides: { expr: 'actor.level - actor.level' } }, 'Expected a whole number from 1 to 1000, got 0'],
    ['negative sides', { count: 1, sides: { expr: '0 - 4' } }, 'Expected a whole number from 1 to 1000, got -4'],
    ['too many sides', { count: 1, sides: { expr: '1001' } }, 'Expected a whole number from 1 to 1000, got 1001'],
    ['a fractional side count', { count: 1, sides: { expr: '6 / 4' } }, 'Expected a whole number from 1 to 1000, got 1.5'],
  ])('reports %s as a problem and adds nothing to the roll', (_name, dice, why) => {
    const bonus = bonusWith({ type: 'rollModifier', value: 1, dice });
    expect(bonus.problems).toEqual([{ label: 'Odd Modifier',
      problem: `Passive roll modifier at /rules/0/steps/0/dice/sides could not be evaluated: ${why}` }]);
    expect(bonus.value).toBe(0);
    expect(bonus.dice).toEqual([]);
  });

  it.each([
    ['no dice', { count: { expr: 'actor.level - actor.level' }, sides: 6 }, '0d6'],
    ['a fractional bonus', { count: 1, sides: 6, bonus: { expr: '1 / 2' } }, '1d6+0.5'],
  ])('reports %s as a problem and adds nothing to the roll', (_name, dice, shown) => {
    const bonus = bonusWith({ type: 'rollModifier', value: 1, dice });
    expect(bonus.problems).toEqual([{ label: 'Odd Modifier',
      problem: `Passive roll modifier dice must be a whole number of dice with sides, got ${shown}` }]);
    expect(bonus.value).toBe(0);
    expect(bonus.dice).toEqual([]);
  });

  it('reports a fractional value and asks for an explicit rounding', () => {
    const bonus = bonusWith({ type: 'rollModifier', value: { expr: '1 / 2' } });
    expect(bonus.problems).toEqual([{ label: 'Odd Modifier',
      problem: 'Passive roll modifier must be a whole number, got 0.5; round it explicitly with floor() or ceil()' }]);
    expect(bonus.value).toBe(0);
  });

  it('reports a value that overflows to a non-number as a problem instead of a bonus', () => {
    const overflow = Array<string>(40).fill('99999999999').join(' * ');
    const bonus = bonusWith({ type: 'rollModifier', value: { expr: overflow } });
    expect(bonus.problems).toEqual([{ label: 'Odd Modifier',
      problem: 'Passive roll modifier at /rules/0/steps/0/value could not be evaluated: Calculation produced a nonfinite number (column 391)' }]);
    expect(bonus.value).toBe(0);
  });

  it('shows a constant division by zero as an invalid source rather than a number', () => {
    const bonus = bonusWith({ type: 'rollModifier', value: { expr: '1 / 0' } });
    expect(bonus.problems).toHaveLength(1);
    expect(bonus.problems![0].problem).toContain('Division by zero');
    expect(bonus.value).toBe(0);
  });
});
