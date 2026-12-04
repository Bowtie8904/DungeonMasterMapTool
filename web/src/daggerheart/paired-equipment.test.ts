import { readFileSync } from 'node:fs';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalogText } from '../test-support/catalog-fixtures';
import { addToSheet, fetchCompendiumCategory, fetchCompendiumIndex, invalidateCompendium, syncPairedEquipment, weaponFrom, type CompendiumFile } from './compendium';
import { emptyCharacter } from './data';
import { updateCharacterAutomation } from './persist';

// The maintained catalogs: the Torch item and the Torch weapon, whose automation is a rules block (the tokenLight rule).
const files: CompendiumFile[] = ['items', 'weapons'].map(category => JSON.parse(liveCatalogText(category)));
const torch = files[1].entries.find(entry => entry.id === 'torch')!;
const sync = (c: ReturnType<typeof emptyCharacter>, previous?: ReturnType<typeof emptyCharacter>) => syncPairedEquipment(c, previous, files);
afterEach(() => { invalidateCompendium(); vi.unstubAllGlobals(); });

describe('paired torches', () => {
  it('adding from either catalog mirrors exactly one unit using the loaded catalogs', async () => {
    vi.stubGlobal('fetch', vi.fn(async (url: string) => new Response(JSON.stringify(url === '/api/compendium'
      ? { categories: files.map(file => ({ category: file.category, label: file.label })) }
      : files.find(file => url.endsWith(`/${file.category}`))))));
    await fetchCompendiumIndex();
    await Promise.all(files.map(file => fetchCompendiumCategory(file.category)));
    const c = emptyCharacter('Hero');
    addToSheet(c, 'weapons', torch);
    expect(c.inventory[0].qty).toBe(1);
    expect(c.carriedWeapons).toHaveLength(1);
    addToSheet(c, 'items', files[0].entries.find(entry => entry.id === 'torch')!);
    expect(c.inventory[0].qty).toBe(2);
    expect(c.carriedWeapons).toHaveLength(2);
  });

  it('retroactively adds one physical Presence d4 secondary weapon for every Loot unit, without duplication', () => {
    const c = emptyCharacter('Hero');
    c.inventory = [{ name: 'Torch', type: 'gear', qty: 3 }];
    updateCharacterAutomation(c, files);
    updateCharacterAutomation(c, files);
    expect(c.carriedWeapons).toHaveLength(3);
    expect(c.carriedWeapons[0]).toMatchObject({ name: 'Torch', pairedItem: 'torch', trait: 'Presence',
      damage: '1d4', damageType: 'phys', slot: 'Secondary', hands: 1,
      feature: { name: 'Light' }, automation: torch.automation });
    expect(c.carriedWeapons[0]).not.toBe(c.carriedWeapons[1]);
    expect(c.inventory[0]).toMatchObject({ qty: 3, pairedWeapon: 'torch' });
  });

  it('adds Loot for weapon-only inventory and preserves active weapons during quantity changes', () => {
    const c = emptyCharacter('Hero');
    c.activeWeapons = [weaponFrom(torch)];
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
    renamed[0].entries.find(entry => entry.id === 'torch')!.name = 'Travel light';
    renamed[1].entries.find(entry => entry.id === 'torch')!.name = 'Burning brand';
    const c = emptyCharacter('Hero');
    c.inventory = [{ name: 'Travel light', type: 'gear', qty: 1 }];
    syncPairedEquipment(c, undefined, renamed);
    expect(c.inventory[0].pairedWeapon).toBe('torch');
    expect(c.carriedWeapons[0].catalog?.id).toBe('torch');
    expect(c.carriedWeapons[0].name).toBe('Burning brand');
  });

  it('removes one Loot unit per deleted weapon, or every weapon for a deleted Loot stack', () => {
    const c = emptyCharacter('Hero');
    c.inventory = [{ name: 'Torch', type: 'gear', qty: 3 }];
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

  it('does not turn custom or differently catalog-linked items into torches', () => {
    const c = emptyCharacter('Hero');
    c.inventory = [
      { name: 'Torch', type: 'gear', qty: 2, custom: true },
      { name: 'Torch', type: 'gear', qty: 1, catalog: { category: 'items', id: 'other', values: {} } },
    ];
    sync(c);
    expect(c.carriedWeapons).toHaveLength(0);
  });
});

// Pairing carries the automation of the Torch catalog weapon (the tokenLight rule), never the old light keys.
describe('paired torches with a v2 catalog weapon', () => {
  const fixture = JSON.parse(readFileSync(new URL('../../../src/test/resources/daggerheart/automation-v2/paired-torch-v2.json', import.meta.url), 'utf8'));
  const v2Files = (): CompendiumFile[] => {
    const copy = structuredClone(files);
    copy[1].entries.find(entry => entry.id === 'torch')!.automation = structuredClone(fixture.automation);
    return copy;
  };
  const syncV2 = (c: ReturnType<typeof emptyCharacter>, previous?: ReturnType<typeof emptyCharacter>) => syncPairedEquipment(c, previous, v2Files());

  it('uses the v2 block of the maintained Torch weapon as the shared host fixture', () => {
    expect((JSON.parse(liveCatalogText('weapons')) as CompendiumFile).entries.find(entry => entry.id === 'torch')!.automation)
      .toEqual(fixture.automation);
  });

  it('gives every new unit the v2 automation and no top-level light keys', () => {
    const c = emptyCharacter('Hero');
    c.inventory = [{ name: 'Torch', type: 'gear', qty: 2 }];
    syncV2(c);
    expect(c.carriedWeapons).toHaveLength(2);
    for (const weapon of c.carriedWeapons) {
      expect(weapon.automation).toEqual(fixture.automation);
      expect(Object.hasOwn(weapon.automation!, 'tokenLight')).toBe(false);
    }
    expect(c.carriedWeapons[0].automation).not.toBe(c.carriedWeapons[1].automation);
  });

  it('gives a row without automation the catalog copy; a row whose automation has no rules keeps its data', () => {
    const c = emptyCharacter('Hero');
    const bare = weaponFrom(torch), empty = weaponFrom(torch), light = weaponFrom(torch), other = weaponFrom(torch);
    delete bare.automation;
    empty.automation = {} as never;
    light.automation = { tokenLight: 'torch', tokenLightSettings: { rangeTiles: 12 } } as never;
    other.automation = { tokenLight: 'torch', notes: 'kept' } as never;
    c.activeWeapons = [bare, empty];
    c.carriedWeapons = [light, other];
    syncV2(c);
    expect(bare.automation).toEqual(fixture.automation);
    expect(empty.automation).toEqual(fixture.automation);
    expect(light.automation).toEqual({ tokenLight: 'torch', tokenLightSettings: { rangeTiles: 12 } });
    expect(other.automation).toEqual({ tokenLight: 'torch', notes: 'kept' });
    expect(c.inventory[0].qty).toBe(4);
  });

  it('replaces a row whose automation is not an object, as the host does', () => {
    const c = emptyCharacter('Hero');
    const text = weaponFrom(torch), list = weaponFrom(torch);
    text.automation = 'x' as never;
    list.automation = [1] as never;
    c.activeWeapons = [text, list];
    syncV2(c);
    expect(text.automation).toEqual(fixture.automation);
    expect(list.automation).toEqual(fixture.automation);
  });

  it('never writes into a v2 row and is idempotent', () => {
    const c = emptyCharacter('Hero');
    const row = weaponFrom(torch);
    row.automation = { rules: [{ id: 'mine', trigger: { type: 'passive' }, steps: [] }] } as never;
    c.activeWeapons = [row];
    syncV2(c);
    syncV2(c);
    expect(row.automation).toEqual({ rules: [{ id: 'mine', trigger: { type: 'passive' }, steps: [] }] });
  });
});
