import { v1CatalogText } from '../catalog-fixtures';
import { describe, expect, it } from 'vitest';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import type { CompendiumFile } from './compendium';

// The v1 runtime checks of these cards (v1 modifiers, roll options and triggers, mitigation, rest benefits and Deathrun) were
// retired (task M2).

const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
function load(c: CharacterSheet, ...ids: string[]) {
  for (const id of ids) {
    const entry = catalog.entries.find(card => card.id === id)!;
    c.loadout.push({ ...entry, type: entry.cardType, text: entry.text ?? '' } as DomainCard);
  }
}

describe('Bone/Valor feedback automation', () => {
  it('exposes Ground Pound damage, deferred Wrangle payment, and a persistent stance', () => {
    const c = emptyCharacter('Hero'); load(c, 'ground-pound', 'wrangle', 'hold-the-line', 'i-see-it-coming');
    expect(c.loadout[0].automation!.rollTriggers![0].damage).toMatchObject({ dice: '4d10+8', fixed: true });
    expect(c.loadout[1].automation!.actions![0].cost).toBeUndefined();
    expect(c.loadout[1].automation!.rollTriggers![0].cost).toEqual({ hope: 1 });
    expect(c.loadout[2].automation!.actions![0].steps![0].effect).toMatchObject({ name: 'Hold the Line', until: 'manual' });
    expect(c.loadout[3].automation!.actions![0]).toMatchObject({ hostOwned: true, sendRoll: { dice: '1d4' }, cost: { stress: 1 } });
  });

  it('Strategic Approach retains automatic rest tokens without manual rest/clear buttons', () => {
    const c = emptyCharacter('Hero'); load(c, 'strategic-approach', 'armorer');
    expect(c.loadout[0].automation!.actions!.map(a => a.id)).toEqual(['spend']);
    expect(c.loadout[1].automation!.rest!.modifiers!.map(m => m.repairAllies)).toEqual([1, 1]);
  });
});
