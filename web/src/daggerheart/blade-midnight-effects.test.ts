import { v1CatalogText } from '../catalog-fixtures';
import { describe, expect, it } from 'vitest';
import type { CompendiumFile } from './compendium';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import type { Automation } from '../automation-v2/v1-types';

// The v1 runtime checks of these cards (v1 actions, roll options, resources and Spellcharge damage rewards) were retired (task M2).

const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));

function load(c: CharacterSheet, id: string): Automation {
  const entry = catalog.entries.find(card => card.id === id)!;
  const card: DomainCard = { name: entry.name, domain: entry.domain!, level: entry.level!,
    type: entry.cardType as DomainCard['type'], recall: entry.recall!, text: entry.text!, automation: entry.automation };
  c.loadout.push(card);
  return card.automation!;
}

describe('Blade and Midnight effect corrections', () => {
  it('links Dark Whispers Stress to its only Spellcast action', () => {
    const c = emptyCharacter('Test');
    const a = load(c, 'dark-whispers');
    expect(a.actions).toHaveLength(1);
    expect(a.actions![0]).toMatchObject({ actionRoll: { trait: 'spellcast' }, cost: { stress: 1 } });
  });
});
