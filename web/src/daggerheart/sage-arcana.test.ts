import { liveCatalogText } from '../test-support/catalog-fixtures';
import { describe, expect, it } from 'vitest';
import type { CompendiumFile } from './compendium';
import { cardFrom } from './compendium';
import { emptyCharacter } from './data';
import { syncResources } from './engine';
import { updateCharacterAutomation } from './persist';

// Refreshing a card's spells from the catalog.
const cards: CompendiumFile = JSON.parse(liveCatalogText('domain-cards'));
const entry = (id: string) => cards.entries.find(card => card.id === id)!;
function character(...ids: string[]) {
  const c = emptyCharacter('Caster');
  c.traits.find(t => t.name === 'Instinct')!.spellcast = true;
  c.traits.find(t => t.name === 'Instinct')!.mod = 3;
  c.hope.on = 6;
  c.stress.slots = 6;
  c.loadout = ids.map(id => cardFrom(entry(id), c));
  syncResources(c);
  return c;
}

describe('Sage and Arcana spell cards', () => {
  it('refreshes existing Tempest loadout and vault cards into independent spells without resetting state', () => {
    const c = character('tempest', 'tempest');
    c.vault.push(c.loadout.pop()!);
    for (const card of [...c.loadout, ...c.vault]) delete card.spells;
    c.hope.on = 2;
    c.usage['card:Tempest'] = { used: 1, per: 'longRest' };
    updateCharacterAutomation(c, [cards]);
    for (const card of [...c.loadout, ...c.vault]) {
      expect(card.spells?.map(spell => spell.name)).toEqual(['Blizzard', 'Hurricane', 'Sandstorm']);
      expect(card.text).toContain('Choose one of the following tempests');
    }
    expect(c.hope.on).toBe(2);
    expect(c.usage['card:Tempest']).toEqual({ used: 1, per: 'longRest' });
  });
});
