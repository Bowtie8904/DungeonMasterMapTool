import { describe, expect, it } from 'vitest';
import { sharedText } from '../daggerheart/text-catalog';
import { cardSubtitle, normalizedPreset, presetCommand, presetProblem, presetUsage, splitArguments, type DicePreset } from './model';

const forage: DicePreset = {
  command: 'forage', name: 'Forage', owner: 'p1', ownerName: 'Bram',
  arguments: [{ name: 'terrain', default: 'forest' }, { name: 'portion dice', default: '1' }],
  dice: [
    { name: 'Find', count: 1, sides: 6, faces: ['Nothing', '{1} herbs', 'Berries', 'Mushrooms', '{1} game', { item: 'Rope' }] },
    { name: 'Quality', count: 1, sides: 6, faces: ['Spoiled', 'Poor', 'Poor', 'Fine', 'Fine', 'Superb'] },
    { name: 'Portions', count: '{2}', sides: 4 },
  ],
  report: 'In the {1} you find {portions} portions of {quality} {find}.',
};
const coin: DicePreset = { command: 'coin', name: 'Coin flip', owner: 'dm', ownerName: 'Gamemaster',
  arguments: [{ name: 'heads', default: '1' }, { name: 'tails', default: '2' }], dice: [{ name: 'Coin', count: 1, sides: 2, faces: ['{1}', '{2}'] }] };

describe('typing a preset', () => {
  it('splits arguments at spaces and keeps quoted phrases together', () => {
    expect(splitArguments(' "dark swamp"  2 ')).toEqual({ args: ['dark swamp', '2'] });
    expect(splitArguments('""')).toEqual({ args: [''] });
    expect(splitArguments('"dark swamp')).toEqual({ error: sharedText('dicePresets.roll.unclosedQuote') });
  });
  it('names the preset and its arguments, or leaves other text alone', () => {
    expect(presetCommand('/Forage "dark swamp" 2', [forage, coin])).toEqual({ preset: 'forage', args: ['dark swamp', '2'] });
    expect(presetCommand('/coin', [forage, coin])).toEqual({ preset: 'coin', args: [] });
    expect(presetCommand('/coin a b c', [coin])).toEqual({ error: sharedText('dicePresets.roll.tooManyArguments', { command: 'coin', count: 2 }) });
    expect(presetCommand('/coins', [coin])).toBeNull();
    expect(presetCommand('hello /coin', [coin])).toBeNull();
    expect(presetUsage(forage)).toBe('/forage [terrain=forest] [portion dice=1]');
  });
});

describe('the editor checks', () => {
  it('accepts a good preset and its own command when it is the one replaced', () => {
    expect(presetProblem(forage, [forage, coin], 'forage', new Set(['rope']))).toBeNull();
  });
  it('names the first problem with the host texts', () => {
    expect(presetProblem({ ...forage, command: 'roll' }, [])).toBe(sharedText('dicePresets.error.commandBuiltIn', { command: 'roll' }));
    expect(presetProblem({ ...forage, command: 'coin' }, [coin])).toBe(sharedText('dicePresets.error.commandTaken', { command: 'coin', owner: 'Gamemaster', name: 'Coin flip' }));
    expect(presetProblem({ ...forage, command: 'for age' }, [])).toBe(sharedText('dicePresets.error.command'));
    expect(presetProblem({ ...forage, report: 'You find {portion}.' }, [])).toBe(sharedText('dicePresets.error.unknownReference', { placeholder: '{portion}' }));
    expect(presetProblem({ ...forage, arguments: [forage.arguments[0], { name: 'portion dice', default: 'a few' }] }, []))
      .toBe(sharedText('dicePresets.error.countDefault', { argument: '{2}' }));
    expect(presetProblem(forage, [], undefined, new Set())).toBe(sharedText('dicePresets.error.unknownItem', { item: 'Rope' }));
    const third = { ...forage, dice: [{ ...forage.dice[0], faces: ['{3} game', '', '', '', '', ''] }] };
    expect(presetProblem(third, [])).toBe(sharedText('dicePresets.error.unknownArgument', { placeholder: '{3}' }));
  });
  it('saves trimmed texts and drops blank faces', () => {
    const saved = normalizedPreset({ ...forage, command: ' Forage ', dice: [{ name: ' Sky ', count: 1, sides: 2, faces: [' ', ''] }] });
    expect(saved.command).toBe('forage');
    expect(saved.dice[0]).toEqual({ name: 'Sky', count: 1, sides: 2 });
  });
});

describe('the card', () => {
  it('shows how the preset was typed and its dice', () => {
    expect(cardSubtitle({ command: 'forage', name: 'Forage', args: ['dark swamp', '2'],
      rows: [{ name: 'Find', sides: 6, values: [2] }, { name: 'Portions', sides: 4, values: [3, 2] }] }))
      .toBe('/forage "dark swamp" 2 · 1d6 + 2d4');
  });
});
