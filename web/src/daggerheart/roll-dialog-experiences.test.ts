// Several Experiences on one roll: each one is chosen from the roll dialog's Experiences menu, costs 1 Hope, adds its modifier
// and shows as its own breakdown line; Experiences the character cannot pay for are offered but unavailable.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { EXPERIENCE_ROLL_TAG, experienceSpend, replacedExperience, rollCostBlocker } from './engine';
import { renderSheetView, SheetBus, type RollRequest } from './view';
import { sharedPlural, sharedText } from './text-catalog';

const ROLL = () => sharedText('rollDialog.go');

function hero(hope: number): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.level = 3;
  c.hope.on = hope; c.hope.slots = 6; c.stress.on = 0; c.stress.slots = 6;
  c.experiences = [{ name: 'Trail', mod: 2 }, { name: 'Scholar', mod: 1 }, { name: 'Sailor', mod: 3 }];
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

async function agilityDialog(c: CharacterSheet) {
  const { body } = installFakeDom();
  const rolls: RollRequest[] = [];
  const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return true; },
    onLog: () => {}, onCommit: async () => true }) as unknown as FakeElement;
  await settle();
  await root.querySelectorAll('div.trait').find(node => node.text().includes('Agility'))!.click();
  await settle();
  return { dialog: body.querySelector('dialog.dh-roll-dialog')!, rolls };
}

const addButton = (dialog: FakeElement) => dialog.querySelector('button.dh-exp-add')!;
const menu = (dialog: FakeElement) => dialog.querySelector('.popup-menu');
const menuItem = (dialog: FakeElement, name: string) => menu(dialog)!.buttons().find(item => item.text().includes(name))!;

async function addExperience(dialog: FakeElement, name: string): Promise<void> {
  await addButton(dialog).click();
  await menuItem(dialog, name).click();
  await settle();
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('several Experiences on a roll', () => {
  it('adds each chosen Experience as its own line, sums their modifiers and spends 1 Hope for each', async () => {
    const c = hero(4);
    const { dialog, rolls } = await agilityDialog(c);
    expect(menu(dialog)).toBeNull();
    await addExperience(dialog, 'Trail');
    await addExperience(dialog, 'Sailor');
    expect(menu(dialog), 'a choice closes the menu').toBeNull();
    const chips = dialog.querySelectorAll('.dh-exp-chip');
    expect(chips.map(chip => chip.text())).toEqual([
      `${sharedText('rollDialog.experienceOption', { name: 'Trail', modifier: '+2' })}×`,
      `${sharedText('rollDialog.experienceOption', { name: 'Sailor', modifier: '+3' })}×`]);
    expect(dialog.querySelector('.dh-exp-total')!.text()).toBe(sharedPlural('rollDialog.experienceHope', 2, { count: 2 }));
    expect(addButton(dialog).text(), 'the Add button turns compact').toBe('+');
    expect(dialog.querySelectorAll('div.muted').some(node => node.text() === sharedText('rollDialog.preview.modifier', { modifier: '+5' }))).toBe(true);
    vi.spyOn(Math, 'random').mockReturnValue(0);
    await dialog.buttons(ROLL())[0].click();
    await settle();
    expect(rolls).toHaveLength(1);
    const lines = rolls[0].contributions!.filter(part => part.label.startsWith(sharedText('roll.breakdown.experience', { name: '' }).trim()));
    expect(lines.map(part => [part.label, part.expression])).toEqual([
      [sharedText('roll.breakdown.experience', { name: 'Trail' }), '2'],
      [sharedText('roll.breakdown.experience', { name: 'Sailor' }), '3']]);
    expect(rolls[0].source!.split(',').filter(tag => tag === EXPERIENCE_ROLL_TAG)).toHaveLength(1);
    expect(c.hope.on, 'the Hope cost equals the number of Experiences').toBe(2);
  });

  it('removes a chosen Experience with its chip button', async () => {
    const c = hero(4);
    const { dialog, rolls } = await agilityDialog(c);
    await addExperience(dialog, 'Trail');
    await addExperience(dialog, 'Scholar');
    const remove = dialog.querySelectorAll('.dh-exp-chip button').find(item => item.ariaLabel === sharedText('rollDialog.experienceRemove', { name: 'Trail' }))!;
    await remove.click();
    await settle();
    expect(dialog.querySelectorAll('.dh-exp-chip')).toHaveLength(1);
    await dialog.buttons(ROLL())[0].click();
    await settle();
    expect(rolls[0].contributions!.some(part => part.label.includes('Trail'))).toBe(false);
    expect(c.hope.on).toBe(3);
  });

  it('offers Experiences the character cannot pay for as unavailable, with the reason', async () => {
    const c = hero(1);
    const { dialog } = await agilityDialog(c);
    await addExperience(dialog, 'Trail');
    await addButton(dialog).click();
    const unaffordable = menuItem(dialog, 'Sailor');
    expect(unaffordable.getAttribute('aria-disabled')).toBe('true');
    expect(unaffordable.text()).toContain(sharedText('rollDialog.experienceUnaffordable'));
    await unaffordable.click();
    await settle();
    expect(dialog.querySelectorAll('.dh-exp-chip'), 'an unavailable Experience cannot be chosen').toHaveLength(1);
  });

  it('hides the row for a character without Experiences', async () => {
    const c = hero(4);
    c.experiences = [];
    const { dialog } = await agilityDialog(c);
    expect(dialog.querySelector('.dh-exp-row')!.hidden).toBe(true);
  });
});

describe('Experience costs', () => {
  const adept = [{ resource: 'stress' as const, multiplier: 2 }];

  it('cost 1 Hope each; a replacement turns one of them into 1 Stress', () => {
    expect(experienceSpend(3)).toEqual({ hope: 3, stress: 0 });
    expect(experienceSpend(3, adept)).toEqual({ hope: 2, stress: 1 });
    expect(experienceSpend(0, adept)).toEqual({ hope: 0, stress: 0 });
  });

  it('apply a replacement to the Experience with the highest modifier', () => {
    expect(replacedExperience([1, 3, 3], adept)).toBe(1);
    expect(replacedExperience([1, 3])).toBe(-1);
  });

  it('block a roll whose Experiences need more Hope than the character has', () => {
    const c = emptyCharacter('Hero');
    c.hope.on = 2; c.hope.slots = 6; c.stress.on = 0; c.stress.slots = 6;
    expect(rollCostBlocker(c, {}, 2)).toBeNull();
    expect(rollCostBlocker(c, {}, 3)).not.toBeNull();
    expect(rollCostBlocker(c, { hope: 1 }, 2), 'other Hope costs of the roll count too').not.toBeNull();
    expect(rollCostBlocker(c, {}, 3, adept)).toBeNull();
  });
});
