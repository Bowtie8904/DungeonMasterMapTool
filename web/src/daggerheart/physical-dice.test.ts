import { afterEach, describe, expect, it } from 'vitest';
import { expressionSides, expressionTotal, previewRolls, replayRolls, rollPhysically } from './physical-dice';
import { fakeThrownDice, type ThrownDice } from '../test-support/thrown-dice';

let dice: ThrownDice | undefined;
afterEach(() => { dice?.restore(); dice = undefined; });

describe('the rule code\'s physical dice', () => {
  it('reads the dice and the total of an expression', () => {
    expect(expressionSides('1d4+2')).toEqual([4]);
    expect(expressionSides('2d6-1d4+1')).toEqual([6, 6, 4]);
    expect(expressionSides('3')).toEqual([]);
    expect(expressionTotal('2d6-1d4+1', [3, 5, 2])).toBe(7);
  });

  it('throws the dice a run needs together, once, and runs again with exactly their faces', async () => {
    dice = fakeThrownDice(() => [3, 2, 6]);
    const runs: number[][] = [];
    const { value, rolls } = await rollPhysically(roll => {
      const totals = [roll('1d4+2'), roll('1d8'), roll('1d6'), roll('5')];
      runs.push(totals);
      return totals;
    });
    expect(dice.throws).toEqual([[4, 8, 6]]);
    expect(value).toEqual([5, 2, 6, 5]);
    expect(rolls).toEqual([{ expression: '1d4+2', value: 5 }, { expression: '1d8', value: 2 }, { expression: '1d6', value: 6 }]);
    expect(runs).toHaveLength(2);
  });

  it('throws again for dice that a thrown face asked for', async () => {
    dice = fakeThrownDice((_sides, at) => at === 0 ? [6] : [3]);
    const { value } = await rollPhysically(roll => {
      const first = roll('1d6');
      return first >= 5 ? [first, roll('1d8')] : [first];
    });
    expect(dice.throws).toEqual([[6], [8]]);
    expect(value).toEqual([6, 3]);
  });

  it('throws nothing for a retry that has the rolls of the earlier attempt', async () => {
    dice = fakeThrownDice();
    const { value } = await rollPhysically(roll => roll('1d4+1') + roll('1d4+1'), [{ expression: '1d4+1', value: 3 }, { expression: '1d4+1', value: 4 }]);
    expect(value).toBe(7);
    expect(dice.throws).toEqual([]);
  });

  it('replays rolls and fails when a rebase asks for a die that was not thrown or leaves one', () => {
    const changed = () => new Error('changed');
    const replay = replayRolls([{ expression: '1d6', value: 4 }], changed);
    expect(replay.roll('1d6')).toBe(4);
    expect(() => replay.roll('1d6')).toThrow('changed');
    const left = replayRolls([{ expression: '1d6', value: 4 }], changed);
    expect(() => left.finish()).toThrow('changed');
  });

  it('gives a preview the thrown faces or a stand-in, and throws no dice', () => {
    dice = fakeThrownDice();
    const preview = previewRolls([{ expression: '1d6', value: 5 }]);
    expect(preview.roll('1d6')).toBe(5);
    expect(preview.pending).toBe(false);
    expect(preview.roll('2d6+1')).toBe(3);
    expect(preview.pending).toBe(true);
    expect(dice.throws).toEqual([]);
  });
});
