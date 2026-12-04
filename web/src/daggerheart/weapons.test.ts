import { liveCatalogText } from '../test-support/catalog-fixtures';
import { describe, expect, it } from 'vitest';
import { weaponFrom, type CompendiumFile } from './compendium';
import { emptyCharacter, type CharacterSheet, type Weapon } from './data';
import { evalValue, weaponAttackBlocker, weaponProfiles, weaponWithProfile } from './engine';
import { attackDamageContext } from './rollbuttons';

const catalog: CompendiumFile = JSON.parse(liveCatalogText('weapons'));
const entry = (id: string) => catalog.entries.find(e => e.id === id)!;
const weapon = (id: string): Weapon => weaponFrom(entry(id));
const featured = (name: string) => catalog.entries.filter(e => e.feature?.name === name);

function hero(...ids: string[]): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.activeWeapons = ids.map(weapon);
  c.armorTrack = { slots: 4, total: 12, on: 1 };
  c.hp = { slots: 6, total: 12, on: 0 };
  return c;
}

// The v1 weapon roll options, triggers, modifiers, mitigations and damage pools were retired (task M2); v2 weapon features are
// covered by the v2 suites (v2-sheet, catalog, surfaces).
describe('weapon catalog automation', () => {
  it('declares alternate profiles for every Versatile and Stockpiled weapon', () => {
    const entries = [...featured('Versatile'), ...featured('Stockpiled')];
    expect(entries.length).toBe(22);
    for (const e of entries) {
      const [profile] = weaponProfiles(weaponFrom(e));
      expect(profile, e.id).toBeDefined();
      expect(profile.damage, e.id).toMatch(/^d\d+(\+\d+)?$/);
    }
    expect(weaponWithProfile(weapon('improved-scepter'), 'Versatile')).toMatchObject({ trait: 'Presence', range: 'Melee', damage: 'd8+3', damageType: 'magic', profile: 'Versatile' });
    expect(weaponWithProfile(weapon('gunblade'), 'Versatile').damageType).toBe('phys');
    expect(weaponWithProfile(weapon('javelins'), 'Stockpiled (thrown)')).toMatchObject({ trait: 'Agility', range: 'Far' });
  });
});

describe('weapon automation rules', () => {
  it('blocks Pompous and unloaded weapons', () => {
    const ego = hero('ego-blade');
    expect(weaponAttackBlocker(ego, ego.activeWeapons[0])).toBeNull();
    ego.traits.find(t => t.name === 'Presence')!.mod = 1;
    expect(weaponAttackBlocker(ego, ego.activeWeapons[0])).toContain('Presence +0 or lower');
    const gun = hero('blunderbuss');
    gun.effects.push({ id: 'unloaded', name: 'Blunderbuss: Unloaded', kind: 'debuff', until: 'manual', unloadedWeapon: 'Blunderbuss' });
    expect(weaponAttackBlocker(gun, gun.activeWeapons[0])).toContain('unloaded');
  });

  it('evaluates armor placeholders before marking the Deflecting slot', () => {
    const c = hero('buckler');
    expect(evalValue('@armor_available', c)).toBe(3);
    expect(evalValue('@armor_score', c)).toBe(0);
  });

  it('carries attack-linked profiles and dice to damage', () => {
    expect(attackDamageContext({ source: 'attack,weaponProfile:Versatile,damageDie:20,action' })).toEqual({ profile: 'Versatile', damageDie: 20 });
    expect(attackDamageContext({ source: 'attack,action' })).toBeUndefined();
  });
});
