// Weapon classifiers (`weapon.classifiers`): copied from the catalog onto the weapon row, replaced by a weapon profile's own
// list, and carried in the roll's trigger metadata for a roll trigger's `weaponClassifiers`.
import { describe, expect, it } from 'vitest';
import { rollMatches } from '../automation/runtime';
import type { Trigger } from '../automation/schema';
import { weaponFrom, type CompendiumEntry } from './compendium';
import { emptyCharacter, type Weapon } from './data';
import { weaponWithProfile } from './engine';
import { sheetRollEvent } from './sheet-roll-event';

const gunEntry = {
  id: 'test-gun', name: 'Test Gun', tier: 1,
  weapon: { slot: 'primary', trait: 'Agility', range: 'Far', damage: { dice: 'd6', bonus: 0, type: 'physical' }, burden: 'One-Handed',
    classifiers: ['ammunition', 'firearm'] },
  automation: { rules: [{ id: 'profile', trigger: { type: 'passive' }, steps: [{ type: 'weaponProfile', label: 'Butt', trait: 'Agility',
    range: 'Melee', damage: { count: 1, sides: 8 }, classifiers: [] }] }] },
} as unknown as CompendiumEntry;

const quiver: Trigger = { type: 'roll', phase: 'before', on: 'damage', activation: 'optional', weaponClassifiers: ['firearm'] };

function damageMeta(weapon: Weapon) {
  const c = emptyCharacter('Hero');
  return sheetRollEvent(c, { tags: ['damage'], weapon });
}

describe('weapon classifiers', () => {
  it('copies the catalog list onto the weapon and carries it in the roll metadata', () => {
    const gun = weaponFrom(gunEntry);
    expect(gun.classifiers).toEqual(['ammunition', 'firearm']);
    const { roll, meta } = damageMeta(gun);
    expect(meta.weapon?.classifiers).toEqual(['ammunition', 'firearm']);
    expect(rollMatches(quiver, roll, meta, 'self', 'x')).toBe(true);
  });

  it('replaces the list while a weapon profile with its own classifiers is used', () => {
    const butt = weaponWithProfile(weaponFrom(gunEntry), 'Butt');
    expect(butt.classifiers).toEqual([]);
    const { roll, meta } = damageMeta(butt);
    expect(rollMatches(quiver, roll, meta, 'self', 'x')).toBe(false);
  });

  it('leaves weapons without classifiers unmatched', () => {
    const { weapon: _w, ...rest } = gunEntry as unknown as { weapon: Record<string, unknown> };
    const plain = weaponFrom({ ...rest, weapon: { ...(gunEntry as unknown as { weapon: object }).weapon, classifiers: undefined } } as unknown as CompendiumEntry);
    expect(plain.classifiers).toBeUndefined();
    const { roll, meta } = damageMeta(plain);
    expect(rollMatches(quiver, roll, meta, 'self', 'x')).toBe(false);
  });
});
