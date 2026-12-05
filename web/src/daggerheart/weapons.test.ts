import { describe, expect, it } from 'vitest';
import { testCatalog } from '../test-support/test-catalogs';
import { weaponFrom, type CompendiumFile } from './compendium';
import { emptyCharacter, type CharacterSheet, type Weapon } from './data';
import { evalValue, weaponAttackBlocker, weaponProfiles, weaponWithProfile } from './engine';
import { sharedText } from './text-catalog';
import { attackDamageContext } from './rollbuttons';

const catalog: CompendiumFile = testCatalog('weapons');
const entry = (id: string) => catalog.entries.find(e => e.id === id)!;
const weapon = (id: string): Weapon => weaponFrom(entry(id));

function hero(...ids: string[]): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.activeWeapons = ids.map(weapon);
  c.armorTrack = { slots: 4, total: 12, on: 1 };
  c.hp = { slots: 6, total: 12, on: 0 };
  return c;
}

describe('weapon catalog automation', () => {
  it('a weaponProfile step declares an alternate profile with its own trait, range and damage', () => {
    // One weapon per profile label the sheet offers; the mechanism is the same step for every weapon.
    const versatile = weapon('test-versatile-weapon');
    const [profile] = weaponProfiles(versatile);
    expect(profile).toMatchObject({ label: 'Versatile', trait: 'Presence', range: 'Melee', damage: 'd8+3' });
    expect(weaponWithProfile(versatile, 'Versatile')).toMatchObject({ trait: 'Presence', range: 'Melee', damage: 'd8+3', damageType: 'magic', profile: 'Versatile' });
    expect(weaponWithProfile(weapon('test-stockpiled-weapon'), 'Stockpiled (thrown)')).toMatchObject({ trait: 'Agility', range: 'Far', damageType: 'phys' });
    expect(weaponWithProfile(versatile, 'No such profile')).toBe(versatile);
    expect(weaponProfiles(weapon('test-blade'))).toEqual([]);
  });
});

describe('weapon automation rules', () => {
  it('blocks a weapon whose weaponRestriction the character misses, and an unloaded weapon', () => {
    const restricted = hero('test-restricted-weapon');
    expect(weaponAttackBlocker(restricted, restricted.activeWeapons[0])).toBeNull();
    restricted.traits.find(t => t.name === 'Presence')!.mod = 1;
    expect(weaponAttackBlocker(restricted, restricted.activeWeapons[0])).toContain('Presence +0 or lower');
    const gun = hero('test-reloading-weapon');
    const name = gun.activeWeapons[0].name;
    gun.effects.push({ id: 'unloaded', name: `${name}: Unloaded`, kind: 'debuff', until: 'manual', unloadedWeapon: name });
    expect(weaponAttackBlocker(gun, gun.activeWeapons[0])).toBe(sharedText('blocked.unloaded', { weapon: name }));
  });

  it('evaluates armor placeholders', () => {
    const c = hero('test-blade');
    expect(evalValue('@armor_available', c)).toBe(3);
    expect(evalValue('@armor_score', c)).toBe(0);
  });

  it('carries attack-linked profiles and dice to damage', () => {
    expect(attackDamageContext({ source: 'attack,weaponProfile:Versatile,damageDie:20,action' })).toEqual({ profile: 'Versatile', damageDie: 20 });
    expect(attackDamageContext({ source: 'attack,action' })).toBeUndefined();
  });
});
