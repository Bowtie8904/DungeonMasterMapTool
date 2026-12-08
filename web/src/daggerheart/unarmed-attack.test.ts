// The default unarmed attack: every character without an active weapon has a two-handed Melee "unarmed" weapon dealing d4
// physical damage with Strength or Finesse; a real weapon or a source-granted weapon (Test Granted Weapon of the test ancestries,
// as Brawler's Strike) replaces it.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { testEntry } from '../test-support/test-catalogs';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { chosenLabels, findChoice, optionLabels, pickChoice } from '../test-support/choice';
import type { CompendiumEntry } from './compendium';
import { emptyCharacter, isUnarmedWeapon, type CharacterSheet } from './data';
import { syncDerived } from './engine';
import { sharedText } from './text-catalog';
import { renderSheetView, SheetBus } from './view';

const UNARMED = sharedText('sheet.equip.unarmedName');
const GRANTING = testEntry('ancestries', 'test-generated-weapon-ancestry').features!
  .find(feature => feature.name === 'Test Granted Weapon')! as NonNullable<CompendiumEntry['features']>[number];

function hero(setup: (c: CharacterSheet) => void = () => {}): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  setup(c);
  syncDerived(c);
  return c;
}

const trait = (c: CharacterSheet, name: string, mod: number) => { c.traits.find(t => t.name === name)!.mod = mod; };
const sword = { name: 'Test Sword', slot: 'Primary', trait: 'Agility', damageType: 'phys', damage: 'd8', range: 'Melee', hands: 1, tier: 1 } as const;

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('default unarmed attack', () => {
  it('is the only active weapon without another weapon: two-handed, Melee, d4 physical', () => {
    const c = hero();
    expect(c.activeWeapons).toEqual([expect.objectContaining({ generated: 'unarmed', name: UNARMED, slot: 'Primary', range: 'Melee',
      damage: 'd4', damageType: 'phys', hands: 2, trait: 'Strength' })]);
  });

  it('uses the higher of Strength and Finesse until the player chooses, then the choice', () => {
    expect(hero(c => { trait(c, 'Finesse', 2); trait(c, 'Agility', 3); }).activeWeapons[0].trait).toBe('Finesse');
    expect(hero(c => { trait(c, 'Finesse', 2); c.unarmedTrait = 'Strength'; }).activeWeapons[0].trait).toBe('Strength');
  });

  it('is replaced by an equipped weapon and returns when it is unequipped', () => {
    const c = hero();
    c.activeWeapons.push({ ...sword });
    syncDerived(c);
    expect(c.activeWeapons.map(w => w.name)).toEqual([sword.name]);
    c.carriedWeapons.push(c.activeWeapons.pop()!);
    syncDerived(c);
    expect(c.activeWeapons.map(w => w.generated)).toEqual(['unarmed']);
    expect(c.carriedWeapons.map(w => w.name)).toEqual([sword.name]);
  });

  it('never appears while a source grants a weapon', () => {
    const c = hero(c => { c.features = [{ ...structuredClone(GRANTING), source: 'Test' }] as CharacterSheet['features']; });
    expect(c.activeWeapons.map(w => w.name)).toEqual([GRANTING.automation!.rules.flatMap(rule => rule.steps)
      .find(step => step.type === 'generatedWeapon')!.name]);
    expect(c.activeWeapons.some(isUnarmedWeapon)).toBe(false);
  });

  it('offers only Strength and Finesse on its weapon row and saves the choice on the sheet', async () => {
    installFakeDom();
    const c = hero();
    const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onLog: () => {}, onCommit: async () => true }) as unknown as FakeElement;
    await settle();
    await root.buttons(sharedText('sheet.tab.equipment'))[0].click();
    const select = findChoice(root, `${UNARMED} trait`)!;
    expect([optionLabels(select), chosenLabels(select)]).toEqual([['Strength', 'Finesse'], ['Strength']]);
    await pickChoice(select, 'Finesse');
    await settle();
    expect([c.unarmedTrait, c.activeWeapons[0].trait]).toEqual(['Finesse', 'Finesse']);
  });
});
