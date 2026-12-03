import { v1CatalogText } from '../catalog-fixtures';
import { describe, expect, it } from 'vitest';
import type { CompendiumFile } from './compendium';

// The v1 Rogue automation (Contacts Everywhere uses, roll options/triggers, Reliable Backup mitigation) is retired (task M2).
const catalog: CompendiumFile = JSON.parse(v1CatalogText('classes'));

describe('Rogue automation', () => {
  it('configures Dark Cloud as a difficulty 15 Spellcast roll', () => {
    const f = catalog.entries.find(e => e.id === 'rogue-nightwalker-specialization')!.features!.find(x => x.name === 'Dark Cloud')!;
    expect(f.automation?.actions?.[0].actionRoll).toEqual({ trait: 'spellcast', difficulty: 15 });
  });
});
