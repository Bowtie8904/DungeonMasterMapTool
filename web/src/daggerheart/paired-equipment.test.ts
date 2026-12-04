import { afterEach, describe, expect, it, vi } from 'vitest';
import { testCatalog } from '../test-support/test-catalogs';
import { addToSheet, fetchCompendiumCategory, fetchCompendiumIndex, invalidateCompendium, syncPairedEquipment, weaponFrom, type CompendiumFile } from './compendium';
import { emptyCharacter } from './data';
import { updateCharacterAutomation } from './persist';

// The test catalogs: the Test Linked Lantern item and weapon (same id, linked by `pairedWeapon`/`pairedItem`); the weapon's automation is
// a rules block (a tokenLight rule).
const ID = 'test-linked-lantern';
const files: CompendiumFile[] = ['items', 'weapons'].map(category => testCatalog(category));
const item = files[0].entries.find(entry => entry.id === ID)!;
const lantern = files[1].entries.find(entry => entry.id === ID)!;
const NAME = item.name;
const sync = (c: ReturnType<typeof emptyCharacter>, previous?: ReturnType<typeof emptyCharacter>) => syncPairedEquipment(c, previous, files);
afterEach(() => { invalidateCompendium(); vi.unstubAllGlobals(); });

describe('paired equipment', () => {
  it('adding from either catalog mirrors exactly one unit using the loaded catalogs', async () => {
    vi.stubGlobal('fetch', vi.fn(async (url: string) => new Response(JSON.stringify(url === '/api/compendium'
      ? { categories: files.map(file => ({ category: file.category, label: file.label })) }
      : files.find(file => url.endsWith(`/${file.category}`))))));
    await fetchCompendiumIndex();
    await Promise.all(files.map(file => fetchCompendiumCategory(file.category)));
    const c = emptyCharacter('Hero');
    addToSheet(c, 'weapons', lantern);
    expect(c.inventory[0].qty).toBe(1);
    expect(c.carriedWeapons).toHaveLength(1);
    addToSheet(c, 'items', item);
    expect(c.inventory[0].qty).toBe(2);
    expect(c.carriedWeapons).toHaveLength(2);
  });

  it('retroactively adds one linked secondary weapon for every Loot unit, as the catalog weapon declares it, without duplication', () => {
    const c = emptyCharacter('Hero');
    c.inventory = [{ name: NAME, type: 'gear', qty: 3 }];
    updateCharacterAutomation(c, files);
    updateCharacterAutomation(c, files);
    expect(c.carriedWeapons).toHaveLength(3);
    const weapon = (lantern as unknown as { weapon: { trait: string; damage: { dice: string } } }).weapon;
    // The catalog's slot, burden and damage type in the sheet's own format.
    expect(c.carriedWeapons[0]).toMatchObject({ name: lantern.name, pairedItem: ID, trait: weapon.trait,
      damage: weapon.damage.dice, damageType: 'phys', slot: 'Secondary', hands: 1,
      feature: { name: lantern.feature!.name }, automation: lantern.automation });
    expect(c.carriedWeapons[0]).not.toBe(c.carriedWeapons[1]);
    expect(c.inventory[0]).toMatchObject({ qty: 3, pairedWeapon: ID });
  });

  it('adds Loot for weapon-only inventory and preserves active weapons during quantity changes', () => {
    const c = emptyCharacter('Hero');
    c.activeWeapons = [weaponFrom(lantern)];
    sync(c);
    expect(c.inventory[0].qty).toBe(1);
    let previous = structuredClone(c);
    c.inventory[0].qty = 3;
    sync(c, previous);
    expect(c.activeWeapons).toHaveLength(1);
    expect(c.carriedWeapons).toHaveLength(2);
    previous = structuredClone(c);
    c.inventory[0].qty = 1;
    sync(c, previous);
    expect(c.activeWeapons).toHaveLength(1);
    expect(c.carriedWeapons).toHaveLength(0);
    previous = structuredClone(c);
    c.inventory[0].qty = 0;
    sync(c, previous);
    expect(c.activeWeapons).toHaveLength(0);
    expect(c.inventory[0].qty).toBe(0);
    sync(c);
    expect(c.carriedWeapons).toHaveLength(0);
  });

  it('keeps distinct item and weapon display names linked by catalog identity', () => {
    const renamed = structuredClone(files);
    renamed[0].entries.find(entry => entry.id === ID)!.name = 'Renamed item';
    renamed[1].entries.find(entry => entry.id === ID)!.name = 'Renamed weapon';
    const c = emptyCharacter('Hero');
    c.inventory = [{ name: 'Renamed item', type: 'gear', qty: 1 }];
    syncPairedEquipment(c, undefined, renamed);
    expect(c.inventory[0].pairedWeapon).toBe(ID);
    expect(c.carriedWeapons[0].catalog?.id).toBe(ID);
    expect(c.carriedWeapons[0].name).toBe('Renamed weapon');
  });

  it('removes one Loot unit per deleted weapon, or every weapon for a deleted Loot stack', () => {
    const c = emptyCharacter('Hero');
    c.inventory = [{ name: NAME, type: 'gear', qty: 3 }];
    sync(c);
    let previous = structuredClone(c);
    c.carriedWeapons.pop();
    sync(c, previous);
    expect(c.inventory[0].qty).toBe(2);
    previous = structuredClone(c);
    c.inventory = [];
    sync(c, previous);
    expect(c.carriedWeapons).toHaveLength(0);
    sync(c);
    expect(c.inventory).toHaveLength(0);
  });

  it('does not link custom or differently catalog-linked items of the same name', () => {
    const c = emptyCharacter('Hero');
    c.inventory = [
      { name: NAME, type: 'gear', qty: 2, custom: true },
      { name: NAME, type: 'gear', qty: 1, catalog: { category: 'items', id: 'other', values: {} } },
    ];
    sync(c);
    expect(c.carriedWeapons).toHaveLength(0);
  });
});

// Pairing carries the automation of the catalog weapon (its rules block), never the old light keys.
describe('paired equipment with a v2 catalog weapon', () => {
  const automation = lantern.automation!;

  it('gives every new unit the v2 automation and no top-level light keys', () => {
    const c = emptyCharacter('Hero');
    c.inventory = [{ name: NAME, type: 'gear', qty: 2 }];
    sync(c);
    expect(c.carriedWeapons).toHaveLength(2);
    for (const weapon of c.carriedWeapons) {
      expect(weapon.automation).toEqual(automation);
      expect(Object.hasOwn(weapon.automation!, 'tokenLight')).toBe(false);
    }
    expect(c.carriedWeapons[0].automation).not.toBe(c.carriedWeapons[1].automation);
  });

  it('gives a row without automation the catalog copy; a row whose automation has no rules keeps its data', () => {
    const c = emptyCharacter('Hero');
    const bare = weaponFrom(lantern), empty = weaponFrom(lantern), light = weaponFrom(lantern), other = weaponFrom(lantern);
    delete bare.automation;
    empty.automation = {} as never;
    light.automation = { tokenLight: 'torch', tokenLightSettings: { rangeTiles: 12 } } as never;
    other.automation = { tokenLight: 'torch', notes: 'kept' } as never;
    c.activeWeapons = [bare, empty];
    c.carriedWeapons = [light, other];
    sync(c);
    expect(bare.automation).toEqual(automation);
    expect(empty.automation).toEqual(automation);
    expect(light.automation).toEqual({ tokenLight: 'torch', tokenLightSettings: { rangeTiles: 12 } });
    expect(other.automation).toEqual({ tokenLight: 'torch', notes: 'kept' });
    expect(c.inventory[0].qty).toBe(4);
  });

  it('replaces a row whose automation is not an object, as the host does', () => {
    const c = emptyCharacter('Hero');
    const text = weaponFrom(lantern), list = weaponFrom(lantern);
    text.automation = 'x' as never;
    list.automation = [1] as never;
    c.activeWeapons = [text, list];
    sync(c);
    expect(text.automation).toEqual(automation);
    expect(list.automation).toEqual(automation);
  });

  it('never writes into a v2 row and is idempotent', () => {
    const c = emptyCharacter('Hero');
    const row = weaponFrom(lantern);
    row.automation = { rules: [{ id: 'mine', trigger: { type: 'passive' }, steps: [] }] } as never;
    c.activeWeapons = [row];
    sync(c);
    sync(c);
    expect(row.automation).toEqual({ rules: [{ id: 'mine', trigger: { type: 'passive' }, steps: [] }] });
  });
});
