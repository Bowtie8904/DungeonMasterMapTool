// `rollTrait` (a trait-swapping option) beside the rest of the roll pipeline on the real attack dialog: passive roll modifiers
// keyed to the new and the old trait, Experience, advantage, and several trait-swapping options. The keyed modifiers and the
// second swap are frozen in test-support/fixtures/daggerheart/roll-trait-attack-dialog.json.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { FakeElement, installFakeDom, settle } from '../test-support/fake-dom';
import { chosenLabels, optionLabels, pickChoice } from '../test-support/choice';
import type { Automation } from '../automation/schema';
import type { CommitRequest } from './automation/surfaces';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type Weapon } from './data';
import { renderSheetView, SheetBus, type RollRequest } from './view';
import { sharedText } from './text-catalog';
import { testEntry } from '../test-support/test-catalogs';
import FIXTURES from '../test-support/fixtures/daggerheart/roll-trait-attack-dialog.json';

type Sheet = ReturnType<typeof emptyCharacter>;

const SWORD: Weapon = { name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: '2d8+1', hands: 1, tier: 1 };
/** The test card with a trait-swapping attack option (its inline default: the higher of Agility and Knowledge). */
const SWAP_CARD = testEntry<{ name: string; automation: Automation }>('domain-cards', 'test-trait-swap-card');
const FIGHTER = SWAP_CARD.automation;
/** The card's name, which its option row shows. */
const SWAP = SWAP_CARD.name;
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
  await root.buttons(sharedText('sheet.tab.equipment'))[0].click();
  await settle();
  await root.buttons().find(button => button.text().startsWith(sharedText('sheet.equip.attack', { modifier: '' })))!.click();
  await settle();
  const dialog = body.querySelector('dialog.dh-roll-dialog')!;
  const rows = dialog.querySelectorAll('div.dh-roll-option-row');
  for (const [name, trait] of Object.entries(how.choices)) {
    // The inline trait choice is the shared picker; an option's label may carry its value ("Finesse (+2)").
    const picker = rows.find(row => row.text().includes(name))!.querySelector('.choice')!;
    await pickChoice(picker, optionLabels(picker).find(label => label === trait || label.startsWith(`${trait} (`))!);
  }
  if (how.experience) {
    await dialog.querySelector('button.dh-exp-add')!.click();
    await dialog.querySelector('.popup-menu')!.buttons().find(item => item.text().includes('Trail'))!.click();
  }
  if (how.advantage) await dialog.buttons().find(button => button.text() === sharedText('rollDialog.advantage', { die: 6 }))!.click();
  await settle();
  const preview = dialog.querySelectorAll('div.muted').map(node => node.text()).find(text => text.includes(sharedText('rollDialog.preview.modifier', { modifier: '' }).trim()));
  // Rows are compared as a set, whatever their source order.
  const chosen = (row: FakeElement) => { const picker = row.querySelector('.choice'); return picker ? chosenLabels(picker)[0]?.split(' (')[0] : undefined; };
  const defaults = rows.map(row => `${row.text().split(' - ')[0]}=${chosen(row)}`).sort();
  vi.spyOn(Math, 'random').mockReturnValue(0);
  await dialog.buttons(sharedText('rollDialog.go'))[0].click();
  await settle();
  vi.restoreAllMocks();
  const sent = rolls[0];
  return { preview, defaults, request: sent && { expression: sent.expression, source: sent.source,
    contributions: sent.contributions?.map(part => [part.label, part.expression]) } };
}

/** Passive roll modifiers of the class feature "Keyed": +2 to Finesse, +5 to Strength and -1 to Knowledge rolls. */
const KEYED = FIXTURES.Keyed as unknown as Automation;

describe('rollTrait on the real attack dialog', () => {
  it.each(['Finesse', 'Strength', 'Knowledge', undefined] as const)(
    'applies the roll modifiers keyed to the chosen trait and drops the old trait\'s (%s)', async choice => {
      const c = sheet([{ name: SWAP, automation: FIGHTER }], KEYED);
      const result = await play(c, { choices: choice ? { [SWAP]: choice } : {} });
      expect(result).toMatchSnapshot();
      const text = JSON.stringify(result.request!.contributions);
      if (choice === 'Strength') expect(text).toContain('5');
    });

  it.each([{ experience: true }, { advantage: true }, { experience: true, advantage: true }])('combines a swapped trait with %o', async how => {
    const c = sheet([{ name: SWAP, automation: FIGHTER }], KEYED);
    const result = await play(c, { choices: { [SWAP]: 'Finesse' }, ...how });
    expect(result).toMatchSnapshot();
    const labels = result.request!.contributions!.map(part => part[0]);
    expect(labels.some(label => label.startsWith('Finesse trait')), 'the swapped trait is rolled').toBe(true);
    expect(labels.some(label => label === sharedText('roll.breakdown.experience', { name: 'Trail' })), 'Experience applies').toBe(!!how.experience);
    expect(labels.includes(sharedText('roll.breakdown.advantage')), 'advantage applies').toBe(!!how.advantage);
  });

  it('lets the first selected swap win', async () => {
    const result = await play(sheet([{ name: SWAP, automation: FIGHTER }, { name: 'Other Swap', automation: OTHER_SWAP }], undefined),
      { choices: { [SWAP]: 'Finesse', 'Other swap': 'Knowledge' } });
    expect(result).toMatchSnapshot();
    // The Finesse swap of the first card is the one used: Finesse is worth 0, Knowledge 3.
    expect(JSON.stringify(result.request!.contributions)).toContain('Finesse trait');
  });

  it('follows source order when the second card swaps first', async () => {
    const choices = { [SWAP]: 'Finesse', 'Other swap': 'Knowledge' };
    const result = await play(sheet([{ name: 'Other Swap', automation: OTHER_SWAP }, { name: SWAP, automation: FIGHTER }], undefined), { choices });
    expect(result).toMatchSnapshot();
    expect(JSON.stringify(result.request!.contributions)).toContain('Knowledge trait');
  });
});
