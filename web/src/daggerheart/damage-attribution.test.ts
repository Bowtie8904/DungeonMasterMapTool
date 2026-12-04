import { describe, expect, it } from 'vitest';
import { v1CatalogText } from '../catalog-fixtures';
import { emptyCharacter, type Weapon } from './data';
import { damageContributions, rollBonus } from './engine';
import type { RollOption } from '../automation-v2/v1-types';

const files = ['classes', 'ancestries', 'communities', 'weapons', 'armor', 'consumables', 'domain-cards', 'transformations', 'items'];
const linkedOptions: Array<{ catalog: string; name: string; option: RollOption }> = [];
function collect(value: unknown, catalog: string, name = ''): void {
  if (Array.isArray(value)) { value.forEach(item => collect(item, catalog, name)); return; }
  if (!value || typeof value !== 'object') return;
  const object = value as Record<string, unknown>;
  if (typeof object.name === 'string') name = object.name;
  for (const [key, child] of Object.entries(object)) {
    if ((key === 'rollOptions' || key === 'conditionalRollOptions') && Array.isArray(child)) {
      for (const option of child as RollOption[]) if (option.linkedDamageTrait) linkedOptions.push({ catalog, name, option });
    }
    collect(child, catalog, name);
  }
}
// v1 roll options of the catalogs, including the v1 originals of the sources R3 rewrote as v2.
for (const file of files) collect(JSON.parse(v1CatalogText(file)), file);

describe('catalog damage attribution', () => {
  it('preserves host-validated weapon labels even when their name contains damage', () => {
    const c = emptyCharacter('Roller');
    const weapon: Weapon = { name: 'Damage Dealer', slot: 'Primary', damage: 'd8+3', damageType: 'phys',
      range: 'Melee', trait: 'Strength', tier: 1, hands: 1 };
    const parts = damageContributions(c, weapon, rollBonus(c, ['damage']));
    expect(parts.map(part => part.label)).toEqual(['Damage Dealer damage (Proficiency 1)', 'Damage Dealer damage bonus']);
  });

  it('identifies all attack-linked trait damage options requiring source handoff', () => {
    expect(linkedOptions.map(({ catalog, name, option }) => [catalog, name, option.id]))
      .toEqual([['domain-cards', 'Rage Up', 'rage1']]);
  });

  // The per-option v1 damage-contribution checks and the v1 effect `damage` pool split were retired with the v1 engine (task M2).
});
