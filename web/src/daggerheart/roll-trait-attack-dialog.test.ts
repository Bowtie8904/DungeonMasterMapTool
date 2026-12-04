// `rollTrait` (a trait-swapping option) beside the rest of the roll pipeline on the real attack dialog: passive roll modifiers
// keyed to the new and the old trait, Experience, advantage, and several trait-swapping options. The keyed modifiers and the
// second swap are frozen in test-support/fixtures/daggerheart/roll-trait-attack-dialog.json.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { FakeElement, installFakeDom, settle } from '../test-support/fake-dom';
import type { Automation } from '../automation/schema';
import type { CommitRequest } from './automation/surfaces';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type Weapon } from './data';
import { renderSheetView, SheetBus, type RollRequest } from './view';
import { liveCatalog } from '../test-support/catalog-fixtures';
import FIXTURES from '../test-support/fixtures/daggerheart/roll-trait-attack-dialog.json';

type Sheet = ReturnType<typeof emptyCharacter>;

const SWORD: Weapon = { name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: '2d8+1', hands: 1, tier: 1 };
const FIGHTER = (() => {
  return (liveCatalog('domain-cards').entries as { id: string; automation: Automation }[]).find(item => item.id === 'versatile-fighter')!.automation;
})();
/** A second trait-swapping option ("Other swap", default on), its texts named as the card "Other Swap" shows them. */
const OTHER_SWAP = FIXTURES['Other Swap'] as unknown as Automation;

interface Card { name: string; automation: Automation }
function sheet(cards: Card[], modifiers: Automation | undefined): Sheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4; c.stress.on = 2; c.hope.slots = 6; c.stress.slots = 6; c.proficiency.on = 2;
  const set = (name: string, mod: number) => { c.traits.find(trait => trait.name === name)!.mod = mod; };
  set('Strength', 1); set('Agility', 2); set('Finesse', 0); set('Instinct', 1); set('Presence', -1); set('Knowledge', 3);
  if (modifiers) c.features = [{ source: 'Class', name: 'Keyed', text: '', automation: structuredClone(modifiers) }];
  c.loadout = cards.map(card => ({ name: card.name, level: 3, domain: 'Blade', type: 'Ability', recall: 1, text: '',
    automation: structuredClone(card.automation) }));
  c.experiences = [{ name: 'Trail', mod: 2 }];
  c.activeWeapons.push({ ...SWORD });
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

interface Play { choices: Record<string, string>; experience?: boolean; advantage?: boolean }
async function play(c: Sheet, how: Play) {
  const { body } = installFakeDom();
  const rolls: RollRequest[] = [];
  const commit = vi.fn(async (_request: CommitRequest) => true);
  const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return true; },
    onCommit: commit }) as unknown as FakeElement;
  await settle();
  await root.buttons('Equipment')[0].click();
  await settle();
  await root.buttons().find(button => button.text().startsWith('Attack '))!.click();
  await settle();
  const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
  const rows = dialog.querySelectorAll('div.dh-roll-option-row');
  for (const [name, trait] of Object.entries(how.choices)) {
    const select = rows.find(row => row.text().includes(name))!.querySelector('select')!;
    select.value = trait;
    await select.dispatch('change');
  }
  if (how.experience) {
    // The Experience control is the select that lists the sheet's Experiences, not a trait choice of an option row.
    const select = dialog.querySelectorAll('select').find(candidate => candidate.querySelectorAll('option').some(option => option.text().startsWith('Trail')))!;
    select.value = '0';
    await select.dispatch('change');
  }
  if (how.advantage) await dialog.buttons().find(button => button.text().startsWith('Advantage'))!.click();
  await settle();
  const preview = dialog.querySelectorAll('div.muted').map(node => node.text()).find(text => /Modifier/.test(text));
  // Rows are compared as a set, whatever their source order.
  const defaults = rows.map(row => `${row.text().split(' - ')[0]}=${row.querySelector('select')?.value}`).sort();
  vi.spyOn(Math, 'random').mockReturnValue(0);
  await dialog.buttons('Roll to chat')[0].click();
  await settle();
  vi.restoreAllMocks();
  const sent = rolls[0];
  return { preview, defaults, request: sent && { expression: sent.expression, source: sent.source,
    contributions: sent.contributions?.map(part => [part.label, part.expression]) } };
}

/** Passive roll modifiers of the class feature "Keyed": +2 to Finesse, +5 to Strength and -1 to Knowledge rolls. */
const KEYED = FIXTURES.Keyed as unknown as Automation;

describe('D2-a rollTrait on the real attack dialog', () => {
  it.each(['Finesse', 'Strength', 'Knowledge', undefined] as const)(
    'applies the roll modifiers keyed to the chosen trait and drops the old trait\'s (%s)', async choice => {
      const c = sheet([{ name: 'Versatile Fighter', automation: FIGHTER }], KEYED);
      const result = await play(c, { choices: choice ? { 'Versatile Fighter': choice } : {} });
      expect(result).toMatchSnapshot();
      const text = JSON.stringify(result.request!.contributions);
      if (choice === 'Strength') expect(text).toContain('5');
    });

  it.each([{ experience: true }, { advantage: true }, { experience: true, advantage: true }])('combines a swapped trait with %o', async how => {
    const c = sheet([{ name: 'Versatile Fighter', automation: FIGHTER }], KEYED);
    const result = await play(c, { choices: { 'Versatile Fighter': 'Finesse' }, ...how });
    expect(result).toMatchSnapshot();
    const labels = result.request!.contributions!.map(part => part[0]);
    expect(labels.some(label => label.startsWith('Finesse trait')), 'the swapped trait is rolled').toBe(true);
    expect(labels.some(label => label.startsWith('Experience - Trail')), 'Experience applies').toBe(!!how.experience);
    expect(labels.includes('Advantage'), 'advantage applies').toBe(!!how.advantage);
  });

  it('lets the first selected swap win', async () => {
    const result = await play(sheet([{ name: 'Versatile Fighter', automation: FIGHTER }, { name: 'Other Swap', automation: OTHER_SWAP }], undefined),
      { choices: { 'Versatile Fighter': 'Finesse', 'Other swap': 'Knowledge' } });
    expect(result).toMatchSnapshot();
    // The Finesse swap of the first card is the one used: Finesse is worth 0, Knowledge 3.
    expect(JSON.stringify(result.request!.contributions)).toContain('Finesse trait');
  });

  it('follows source order when the second card swaps first', async () => {
    const choices = { 'Versatile Fighter': 'Finesse', 'Other swap': 'Knowledge' };
    const result = await play(sheet([{ name: 'Other Swap', automation: OTHER_SWAP }, { name: 'Versatile Fighter', automation: FIGHTER }], undefined), { choices });
    expect(result).toMatchSnapshot();
    expect(JSON.stringify(result.request!.contributions)).toContain('Knowledge trait');
  });
});
