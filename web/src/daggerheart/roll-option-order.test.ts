// The sheet order a roll lists its automation options in (rollOptionSourceIndex): armor, weapons, features, heritage, cards, items, effects;
// a name listed twice matches its own automation first.
import { describe, expect, it } from 'vitest';
import { emptyCharacter, type CharacterSheet } from './data';
import { rollOptionSourceIndex } from './engine';

function sheet(): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.features = [
    { source: 'Class', name: 'Twin', text: '', automation: { rules: [] } },
    { source: 'Class', name: 'Twin', text: '', automation: { rules: [] } },
  ] as unknown as CharacterSheet['features'];
  c.inventory = [{ name: 'Charm', note: '', type: 'gear', qty: 1, automation: { rules: [] } }] as unknown as CharacterSheet['inventory'];
  return c;
}

describe('roll option order', () => {
  it('places a source by its own automation, then by its key alone', () => {
    const c = sheet();
    const [first, second] = c.features.map(feature => feature.automation as object);
    expect(rollOptionSourceIndex(c, [], { key: 'feat:Twin', automation: second })).toBe(1);
    expect(rollOptionSourceIndex(c, [], { key: 'feat:Twin', automation: first })).toBe(0);
    // A key whose automation is not on the sheet (a copy, a spell of the source) takes the first source of that key.
    expect(rollOptionSourceIndex(c, [], { key: 'feat:Twin', automation: { rules: [] } })).toBe(0);
    expect(rollOptionSourceIndex(c, [], { key: 'item:Charm:roll:spark', automation: {} })).toBe(2);
  });

  it('places an unknown source last', () => {
    expect(rollOptionSourceIndex(sheet(), [], { key: 'feat:Missing' })).toBe(Number.MAX_SAFE_INTEGER);
  });
});
