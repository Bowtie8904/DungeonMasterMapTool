import { describe, expect, it } from 'vitest';
import { emptyCharacter, type Weapon } from './data';
import { damageContributions, rollBonus } from './engine';

describe('catalog damage attribution', () => {
  it('preserves host-validated weapon labels even when their name contains damage', () => {
    const c = emptyCharacter('Roller');
    const weapon: Weapon = { name: 'Damage Dealer', slot: 'Primary', damage: 'd8+3', damageType: 'phys',
      range: 'Melee', trait: 'Strength', tier: 1, hands: 1 };
    const parts = damageContributions(c, weapon, rollBonus(c, ['damage']));
    expect(parts.map(part => part.label)).toEqual(['Damage Dealer damage (Proficiency 1)', 'Damage Dealer damage bonus']);
  });
});
