// The archived v1 Dread card data. The cases that played the cards through the v1 engine (actions, roll options and triggers,
// uses, v1 resources and mitigation) were retired with it (task M2).
import { v1CatalogText } from '../catalog-fixtures';
import { describe, expect, it } from 'vitest';
import type { CompendiumFile } from './compendium';

const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
const entry = (id: string) => catalog.entries.find(card => card.id === id)!;
const rules = (id: string) => entry(id).automation!;

describe('Dread online automation', () => {
  it('rolls Summon Horror and positive-Hope Darkfire immediately using Spellcast dice', () => {
    expect(rules('summon-horror').actions![0]).toMatchObject({ hostOwned: true, damage: { dice: 'd8+1', count: 'spellcast' } });
    expect(rules('darkfire').actions![0]).toMatchObject({
      hostOwned: true, selectAmount: { resource: 'hope', min: 1 }, damage: { dice: 'd8+6', count: 'spellcast' },
    });
  });
});
