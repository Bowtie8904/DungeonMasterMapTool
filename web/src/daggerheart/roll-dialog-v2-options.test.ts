// Before-roll v2 options in the sheet's roll dialog, with live catalog entries where one exists: an Experience cost replacement
// (Adept) with an Experience refund (Honed Expertise), an item an option uses up (Attune Potion), an inline amount (Know the Tide)
// and an option whose table runs after the send (retried when the host declines its commit).
import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalog } from '../test-support/catalog-fixtures';
import type { Automation } from '../automation-v2/schema';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { withTexts } from '../test-support/automation-texts';
import { installFakeDom, openDialog, settle, type FakeElement } from '../test-support/fake-dom';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { renderSheetView, SheetBus, type RollRequest } from './view';

type Feature = { name: string; text: string; automation?: Automation };
type Entry = { id: string; name: string; text: string; automation?: Automation; features?: Feature[] };
const entry = (category: string, id: string): Entry => liveCatalog<{ entries: Entry[] }>(category).entries.find(item => item.id === id)!;
const feature = (category: string, id: string, name: string): Feature => entry(category, id).features!.find(item => item.name === name)!;

function hero(setup: (c: CharacterSheet) => void): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.level = 3;
  c.hope.on = 4; c.hope.slots = 6; c.stress.on = 0; c.stress.slots = 6;
  c.traits.find(trait => trait.name === 'Instinct')!.mod = 2;
  setup(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function render(c: CharacterSheet, commit = vi.fn(async (_request: V2CommitRequest) => true)) {
  const rolls: RollRequest[] = [];
  const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return true; },
    onLog: () => {}, onV2Commit: commit }) as unknown as FakeElement;
  return { root, rolls, commit };
}

/** Opens the roll dialog of a trait. */
async function traitDialog(body: FakeElement, root: FakeElement, trait: string): Promise<FakeElement> {
  await settle();
  await root.querySelectorAll('div.trait').find(node => node.text().includes(trait))!.click();
  await settle();
  return body.querySelector('div.dh-rolldlg-backdrop')!;
}

const optionRow = (dialog: FakeElement, text: string) =>
  dialog.querySelectorAll('div.dh-roll-option-row').find(row => row.text().includes(text))!;

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('Experience cost replacement and refund', () => {
  const wizard = (c: CharacterSheet) => {
    c.features = [
      { source: 'Subclass', ...feature('classes', 'wizard-school-of-knowledge-foundation', 'Adept') },
      { source: 'Subclass', ...feature('classes', 'wizard-school-of-knowledge-mastery', 'Honed Expertise') },
    ] as CharacterSheet['features'];
    c.experiences = [{ name: 'Trail', mod: 2 }];
  };

  it('Adept marks a Stress instead of spending Hope and doubles the Experience; Honed Expertise refunds it on a 5 or higher', async () => {
    for (const [random, refunded] of [[0.9, true], [0, false]] as const) {
      const { body } = installFakeDom();
      const c = hero(wizard);
      const ui = render(c);
      const dialog = await traitDialog(body, ui.root, 'Agility');
      const adept = optionRow(dialog, 'Adept');
      await adept.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      // The replacement needs an Experience.
      expect(dialog.buttons('Roll to chat')[0].disabled).toBe(true);
      expect(dialog.text()).toContain('Select an Experience to use Adept');
      const select = dialog.querySelector('select')!;
      select.value = '0';
      await select.dispatch('change');
      await settle();
      vi.spyOn(Math, 'random').mockReturnValue(random);
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      vi.restoreAllMocks();
      expect(ui.rolls).toHaveLength(1);
      const refund = ui.rolls[0].contributions!.find(part => part.notes?.some(note => note.label === 'Experience cost'))!;
      expect(refund.label).toMatch(/^Honed Expertise: 1d6 = [1-6]$/);
      expect(refund.notes).toEqual([{ label: 'Experience cost', impact: refunded ? '1 Stress refunded' : '1 Stress spent' }]);
      // The Experience counts twice.
      expect(ui.rolls[0].contributions!.some(part => part.label.includes('Trail') && part.expression === '4')).toBe(true);
    }
  });
});

describe('options that use up an item', () => {
  const potion = (qty: number) => (c: CharacterSheet) => {
    const found = entry('consumables', 'attune-potion');
    c.inventory = [{ name: found.name, note: '', type: 'consumable', qty, automation: found.automation }] as CharacterSheet['inventory'];
  };

  it('Attune Potion: sends +1 on an Instinct roll and commits the used potion', async () => {
    const { body } = installFakeDom();
    const c = hero(potion(1));
    const ui = render(c);
    const dialog = await traitDialog(body, ui.root, 'Instinct');
    await optionRow(dialog, 'Attune Potion').querySelector('input[type="checkbox"]')!.toggle(true);
    await settle();
    expect(dialog.buttons('Roll to chat')[0].disabled).toBe(false);
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    expect(ui.commit).toHaveBeenCalledOnce();
    expect(ui.commit.mock.calls[0][0].runs.flatMap(run => run.result.operations).map(op => op.type)).toContain('consumeItem');
  });
});

describe('inline amounts', () => {
  const seaborne = (c: CharacterSheet) => {
    c.heritage = [{ source: 'Community', ...feature('communities', 'seaborne', 'Know the Tide') }] as CharacterSheet['heritage'];
    // The tokens are a shared pool, held in the sheet's resources.
    c.resources = { tide: 2 };
  };

  it('Know the Tide: blocks an amount outside the tokens held and spends the chosen tokens for the bonus', async () => {
    const { body } = installFakeDom();
    const c = hero(seaborne);
    const ui = render(c);
    const dialog = await traitDialog(body, ui.root, 'Agility');
    const row = optionRow(dialog, 'Know the Tide');
    await row.querySelector('input[type="checkbox"]')!.toggle(true);
    await settle();
    const amount = row.querySelectorAll('input').find(input => input.type === 'number')!;
    amount.value = '3';
    await amount.dispatch('input');
    await settle();
    expect(dialog.buttons('Roll to chat')[0].disabled).toBe(true);
    expect(dialog.text()).toMatch(/Tide tokens.*1.*2/);
    amount.value = '2';
    await amount.dispatch('input');
    await settle();
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    expect(ui.rolls[0].contributions!.some(part => part.expression === '2')).toBe(true);
    expect(ui.commit.mock.calls[0][0].runs[0].result.operations).toContainEqual(expect.objectContaining({ type: 'spend', amount: 2 }));
  });
});

describe('options that run after the send', () => {
  const omen = withTexts({ rules: [{ id: 'omen', label: 'Omen', trigger: { type: 'roll', phase: 'before', on: 'action', activation: 'optional' },
    steps: [{ type: 'rollModifier', value: 1 },
      { type: 'table', dice: { count: 1, sides: 2 }, outcomes: [{ min: 1, max: 1, text: 'Low omen.', steps: [] },
        { min: 2, max: 2, text: 'High omen.', steps: [{ type: 'change', operation: 'gain', resource: { track: 'hope' }, amount: 1 }] }] }],
    presentation: { optionId: 'omen' } }] }, 'Omens', 'Class') as unknown as Automation;

  it('asks to try again when the host declines the commit after the roll was sent, and stops on cancel', async () => {
    for (const retry of [true, false]) {
      const { body } = installFakeDom();
      const c = hero(sheet => { sheet.features = [{ source: 'Class', name: 'Omens', text: '', automation: omen }] as CharacterSheet['features']; });
      const ui = render(c);
      ui.commit.mockResolvedValueOnce(false);
      const dialog = await traitDialog(body, ui.root, 'Agility');
      await optionRow(dialog, 'Omen').querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      void dialog.buttons('Roll to chat')[0].click();
      await settle();
      expect(ui.rolls).toHaveLength(1);
      const prompt = openDialog(body)!;
      expect(prompt.text()).toContain('Omen');
      await prompt.buttons(retry ? 'Try again' : 'Cancel')[0].click();
      await settle();
      expect(ui.commit).toHaveBeenCalledTimes(retry ? 2 : 1);
      expect(ui.rolls).toHaveLength(1);
      // A retry replays the table result the first attempt drew.
      if (retry) expect(ui.commit.mock.calls[1][0].runs[0].result.operations)
        .toEqual(ui.commit.mock.calls[0][0].runs[0].result.operations);
    }
  });
});
