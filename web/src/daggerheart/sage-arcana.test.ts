import { v1CatalogText } from '../catalog-fixtures';
import { describe, expect, it } from 'vitest';
import type { CompendiumFile } from './compendium';
import { cardFrom } from './compendium';
import { emptyCharacter } from './data';
import { syncResources } from './engine';
import { updateCharacterAutomation } from './persist';

// The v1 Sage/Arcana automation (sheet actions, roll options/triggers, pools, mitigation) is retired (task M2);
// what remains covers the archived catalog shape and the spell refresh.
const cards: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
const consumables: CompendiumFile = JSON.parse(v1CatalogText('consumables'));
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

describe('Sage and Arcana online automation', () => {
  it('groups Conjure Swarm into independent beetle and Fire Flies spells', () => {
    const swarm = entry('conjure-swarm');
    expect(swarm.spells!.map(s => s.name)).toEqual(['Tekaira Armored Beetles', 'Fire Flies']);
    expect(swarm.spells![0].automation!.actions![0].cost).toEqual({ stress: 1 });
    expect(swarm.spells![1].automation!.conditionalRollTriggers![0]).toMatchObject({
      on: 'card:Fire Flies', cost: { hope: 1 }, damage: { dice: '2d8+3' },
    });
  });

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

  it('adds all five automated foraged consumables, including a one-die reroll charm', () => {
    const items = consumables.entries.filter(e => e.id.startsWith('foraged-'));
    expect(items).toHaveLength(5);
    expect(items.every(e => e.automation?.actions?.length)).toBe(true);
    expect(items.find(e => e.id === 'foraged-rune')!.automation!.rollOptions![0]).toMatchObject({ roll: 'spellcast', value: 2, consumeItem: true });
    expect(items.find(e => e.id === 'foraged-charm')!.automation!.actions![0].steps![0].effect!.rollTriggers![0]).toMatchObject({ on: 'any', rerollAnyDie: true, endEffect: 'Foraged Luck Charm' });
  });
});
