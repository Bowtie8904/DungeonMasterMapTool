import { readFileSync } from 'node:fs';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Automation } from '../automation-v2/convert-v1';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { addToSheet, fetchCompendiumCategory, fetchCompendiumIndex, invalidateCompendium, syncPairedEquipment, weaponFrom, type CompendiumFile } from './compendium';
import { emptyCharacter } from './data';
import { updateCharacterAutomation } from './persist';

// The v1 catalogs (before R3 rewrote the Torch weapon as v2); the v2 describe below covers the live file.
const files: CompendiumFile[] = ['items', 'weapons'].map(category => JSON.parse(v1CatalogText(category)));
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
      feature: { name: 'Light' }, automation: { tokenLight: 'torch' } });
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

  it('repairs missing light metadata on existing equipped torch weapons', () => {
    const c = emptyCharacter('Hero');
    const weapon = weaponFrom(torch);
    delete weapon.automation;
    c.activeWeapons = [weapon];
    sync(c);
    expect(c.activeWeapons[0].automation?.tokenLight).toBe('torch');
    expect(c.activeWeapons[0].automation?.tokenLightSettings).toEqual(torch.automation?.tokenLightSettings);
    expect(c.inventory[0].qty).toBe(1);
  });

  it('repairs missing light settings without replacing explicit equipment overrides', () => {
    const c = emptyCharacter('Hero');
    const weapon = weaponFrom(torch);
    weapon.automation = { tokenLight: 'torch' };
    c.activeWeapons = [weapon];
    sync(c);
    expect(weapon.automation.tokenLightSettings?.rangeTiles).toBe(6);
    expect(weapon.automation.tokenLightSettings).not.toBe(torch.automation?.tokenLightSettings);
    weapon.automation.tokenLightSettings = { rangeTiles: 12, color: '#ffffff' };
    sync(c);
    expect(weapon.automation.tokenLightSettings).toEqual({ rangeTiles: 12, color: '#ffffff' });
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

// Task G3g: once the Torch catalog weapon is v2, pairing carries its v2 automation (the tokenLight rule), never the v1 keys.
describe('paired torches with a v2 catalog weapon', () => {
  const fixture = JSON.parse(readFileSync(new URL('../../../src/test/resources/daggerheart/automation-v2/paired-torch-v2.json', import.meta.url), 'utf8'));
  const v2Files = (): CompendiumFile[] => {
    const copy = structuredClone(files);
    copy[1].entries.find(entry => entry.id === 'torch')!.automation = structuredClone(fixture.automation);
    return copy;
  };
  const syncV2 = (c: ReturnType<typeof emptyCharacter>, previous?: ReturnType<typeof emptyCharacter>) => syncPairedEquipment(c, previous, v2Files());

  it('uses the converter output of the catalog weapon as the shared host fixture', () => {
    expect(convertV1Automation(torch.automation, 'weapons', '/automation')).toEqual(fixture.automation);
    // Since R3 the maintained Torch weapon is this v2 block.
    expect((JSON.parse(liveCatalogText('weapons')) as CompendiumFile).entries.find(entry => entry.id === 'torch')!.automation)
      .toEqual(fixture.automation);
  });

  it('gives every new unit the v2 automation and no v1 light keys', () => {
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

  it('repairs v1 rows that hold nothing but the catalog light, and keeps an explicit override', () => {
    const c = emptyCharacter('Hero');
    const bare = weaponFrom(torch), light = weaponFrom(torch), custom = weaponFrom(torch), other = weaponFrom(torch);
    delete bare.automation;
    light.automation = { tokenLight: 'torch', tokenLightSettings: structuredClone(torch.automation!.tokenLightSettings!) };
    custom.automation = { tokenLight: 'torch', tokenLightSettings: { rangeTiles: 12 } };
    other.automation = { tokenLight: 'torch', notes: 'kept' } as never;
    c.activeWeapons = [bare, light];
    c.carriedWeapons = [custom, other];
    syncV2(c);
    expect(bare.automation).toEqual(fixture.automation);
    expect(light.automation).toEqual(fixture.automation);
    expect(custom.automation).toEqual({ tokenLight: 'torch', tokenLightSettings: { rangeTiles: 12 } });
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

  it('keeps a v1 light row when the v2 catalog weapon has no tokenLight step', () => {
    const copy = v2Files();
    copy[1].entries.find(entry => entry.id === 'torch')!.automation = { rules: [{ id: 'other', trigger: { type: 'passive' }, steps: [] }] } as never;
    const c = emptyCharacter('Hero');
    const light = weaponFrom(torch), bare = weaponFrom(torch);
    light.automation = { tokenLight: 'torch' };
    delete bare.automation;
    c.activeWeapons = [light, bare];
    syncPairedEquipment(c, undefined, copy);
    expect(light.automation).toEqual({ tokenLight: 'torch' });
    expect(bare.automation).toEqual({ rules: [{ id: 'other', trigger: { type: 'passive' }, steps: [] }] });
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
