// The SRD throwing rule (`weapon.throwable`): the Throw attack after a weapon's own attacks on its equipped card and Quick
// Access entry (Finesse, Very Close), the unequip once the attack is sent, and the throw's damage from the chat Damage button.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { FakeElement, installFakeDom, settle } from '../test-support/fake-dom';
import { testCatalog } from '../test-support/test-catalogs';
import { weaponFrom, type CompendiumFile } from './compendium';
import { emptyCharacter, type CharacterSheet } from './data';
import { canThrow, rollWeaponNamed, thrownWeapon } from './engine';
import { attackDamageContext } from './rollbuttons';
import { favoriteKey } from './quick-access';
import { renderSheetView, SheetBus, type RollRequest } from './view';
import { sharedText } from './text-catalog';

const catalog: CompendiumFile = testCatalog('weapons');
const weapon = (id: string) => weaponFrom(catalog.entries.find(e => e.id === id)!);

function hero(id = 'test-throwable-blade'): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.traits.find(t => t.name === 'Finesse')!.mod = 2;
  c.traits.find(t => t.name === 'Agility')!.mod = -1;
  c.activeWeapons = [weapon(id)];
  return c;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

const throwLabel = (modifier: string) => sharedText('sheet.equip.throw', { modifier });
const isThrow = (button: FakeElement) => button.text().startsWith(throwLabel(''));

async function render(c: CharacterSheet, quick = false) {
  const { body } = installFakeDom();
  const rolls: RollRequest[] = [];
  const bus = new SheetBus();
  let quickNode: FakeElement | undefined;
  const root = renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; },
    ...quick && { quickAccessVisible: () => true, onQuickAccess: (node: HTMLElement | null) => { quickNode = (node ?? undefined) as unknown as FakeElement | undefined; } } }) as unknown as FakeElement;
  await settle();
  if (!quick) await root.buttons(sharedText('sheet.tab.equipment'))[0].click();
  await settle();
  return { body, rolls, bus, root, quick: () => quickNode };
}

async function rollDialog(body: FakeElement) {
  const dialog = body.querySelector('dialog.dh-roll-dialog')!;
  vi.spyOn(Math, 'random').mockReturnValue(0.5);
  await dialog.buttons(sharedText('rollDialog.go'))[0].click();
  await settle();
  vi.restoreAllMocks();
}

describe('throwable weapons', () => {
  it('reads the catalog flag and throws with Finesse at Very Close range', () => {
    const blade = weapon('test-throwable-blade');
    expect(blade.throwable).toBe(true);
    expect(weapon('test-blade').throwable).toBeUndefined();
    expect(thrownWeapon(blade)).toMatchObject({ trait: 'Finesse', range: 'Very Close', damage: blade.damage, thrown: true });
    expect(attackDamageContext({ source: 'attack,trait:Finesse,action,thrown' })).toEqual({ thrown: true });
  });

  it('offers the throw only for a throwable Melee weapon: farther ranges gain nothing from it', () => {
    const blade = weapon('test-throwable-blade');
    expect(canThrow(blade)).toBe(true);
    expect(canThrow({ ...blade, range: 'Very Close' })).toBe(false);
    expect(canThrow({ ...blade, throwable: undefined })).toBe(false);
    expect(canThrow({ ...blade, generated: 'feature' })).toBe(false);
  });

  it('finds a thrown weapon among carried weapons only for a thrown roll of a throwable weapon', () => {
    const c = hero();
    const blade = c.activeWeapons[0];
    c.activeWeapons = []; c.carriedWeapons = [blade];
    expect(rollWeaponNamed(c, blade.name)).toBeUndefined();
    expect(rollWeaponNamed(c, blade.name, { thrown: true })).toMatchObject({ name: blade.name, range: 'Very Close', thrown: true });
    c.carriedWeapons = [{ ...blade, throwable: undefined }];
    expect(rollWeaponNamed(c, blade.name, { thrown: true })).toBeUndefined();
  });

  it('offers no Throw attack for a weapon without the flag', async () => {
    const ui = await render(hero('test-blade'));
    expect(ui.root.buttons().some(isThrow)).toBe(false);
  });

  it('adds a Throw row after the attack rows, unequips the weapon once the throw is sent, and rolls its damage as thrown', async () => {
    const c = hero();
    const blade = c.activeWeapons[0];
    const ui = await render(c);
    const slot = ui.root.querySelector('div.slot')!;
    const rows = slot.querySelectorAll('div.gear-roll');
    expect(rows.at(-1)!.classList.contains('gear-roll-throw')).toBe(true);
    expect(rows.at(-1)!.text()).toContain('Finesse');
    expect(rows.at(-1)!.text()).toContain('Very Close');
    // Only the Throw button: no second Damage button.
    expect(rows.at(-1)!.buttons().map(button => button.text())).toEqual([throwLabel('+2')]);
    await rows.at(-1)!.buttons()[0].click();
    await settle();
    await rollDialog(ui.body);
    expect(ui.rolls).toHaveLength(1);
    expect(ui.rolls[0].source!.split(',')).toEqual(expect.arrayContaining(['attack', 'trait:Finesse', 'thrown']));
    expect(ui.rolls[0].weapon).toBe(blade.name);
    expect(c.activeWeapons.some(w => w.name === blade.name)).toBe(false);
    expect(c.carriedWeapons.some(w => w.name === blade.name)).toBe(true);
    // The chat card's Damage button still finds the thrown weapon and tags its damage as thrown.
    expect(ui.bus.damage?.(blade.name, false, undefined, undefined, undefined, undefined, 'hope', { thrown: true })).toBe(true);
    await settle();
    await rollDialog(ui.body);
    expect(ui.rolls).toHaveLength(2);
    expect(ui.rolls[1].source!.split(',')).toEqual(expect.arrayContaining(['damage', 'thrown']));
  });

  it('shows the Throw attack in the weapon\'s Quick Access entry', async () => {
    const c = hero();
    c.quickAccessFavorites = [favoriteKey('weapon', c.activeWeapons[0])];
    const ui = await render(c, true);
    expect(ui.quick()?.buttons().some(isThrow)).toBe(true);
  });
});
