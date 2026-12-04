import { describe, expect, it } from 'vitest';
import { testCatalog, testEntry } from '../test-support/test-catalogs';
import type { CompendiumEntry, CompendiumFile } from './compendium';
import { cardFrom } from './compendium';
import { emptyCharacter } from './data';
import { syncResources } from './engine';
import { updateCharacterAutomation } from './persist';

// Refreshing a card's spells from the catalog: "Test Spell Choice Card" declares several spells to choose from.
const cards: CompendiumFile = testCatalog('domain-cards');
const SPELLS = testEntry<CompendiumEntry>('domain-cards', 'test-spell-choice-card');
function character(...entries: CompendiumEntry[]) {
  const c = emptyCharacter('Caster');
  c.traits.find(t => t.name === 'Instinct')!.spellcast = true;
  c.traits.find(t => t.name === 'Instinct')!.mod = 3;
  c.hope.on = 6;
  c.stress.slots = 6;
  c.loadout = entries.map(entry => cardFrom(entry, c));
  syncResources(c);
  return c;
}

describe('spell choice cards', () => {
  it('refreshes existing loadout and vault cards into independent spells without resetting state', () => {
    const c = character(SPELLS, SPELLS);
    c.vault.push(c.loadout.pop()!);
    for (const card of [...c.loadout, ...c.vault]) { delete card.spells; card.text = ''; }
    c.hope.on = 2;
    c.usage[`card:${SPELLS.name}`] = { used: 1, per: 'longRest' };
    updateCharacterAutomation(c, [cards]);
    const [loadout, vault] = [...c.loadout, ...c.vault];
    for (const card of [loadout, vault]) {
      expect(card.spells?.map(spell => spell.name)).toEqual(SPELLS.spells!.map(spell => spell.name));
      expect(card.text).toBe(SPELLS.text);
    }
    // Each card holds its own copy of the spells.
    expect(loadout.spells).not.toBe(vault.spells);
    expect(c.hope.on).toBe(2);
    expect(c.usage[`card:${SPELLS.name}`]).toEqual({ used: 1, per: 'longRest' });
  });
});
