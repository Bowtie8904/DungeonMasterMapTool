// Before-roll automation options in the sheet's roll dialog, with test catalog entries: an Experience cost replacement
// (test-experience-swap-card) with an Experience refund (test-experience-refund-card), an item an option uses up
// (test-option-draught), an inline amount (test-token-bonus-card) and an option whose table runs after the send (retried when the
// host declines its commit).
import { afterEach, describe, expect, it, vi } from 'vitest';
import { testEntry } from '../test-support/test-catalogs';
import type { Automation, Step } from '../automation/schema';
import type { CommitRequest } from './automation/surfaces';
import { withTexts } from '../test-support/automation-texts';
import { installFakeDom, openDialog, settle, type FakeElement } from '../test-support/fake-dom';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { rollCostBlocker } from './engine';
import { renderSheetView, SheetBus, type RollRequest } from './view';
import { sharedPlural, sharedText } from './text-catalog';
import { localFaces, setRollFaces } from '../dice3d/physical-roll';

type Feature = { name: string; text: string; automation: Automation };
const entry = (category: string, id: string): Feature => testEntry<Feature>(category, id);
/** A test card held as a class feature. */
const feature = (id: string): Feature => entry('domain-cards', id);
const ROLL = () => sharedText('rollDialog.go');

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

function render(c: CharacterSheet, commit = vi.fn(async (_request: CommitRequest) => true)) {
  const rolls: RollRequest[] = [];
  const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return true; },
    onLog: () => {}, onCommit: commit }) as unknown as FakeElement;
  return { root, rolls, commit };
}

/** Opens the roll dialog of a trait. */
async function traitDialog(body: FakeElement, root: FakeElement, trait: string): Promise<FakeElement> {
  await settle();
  await root.querySelectorAll('div.trait').find(node => node.text().includes(trait))!.click();
  await settle();
  return body.querySelector('dialog.dh-roll-dialog')!;
}

const optionRow = (dialog: FakeElement, text: string) =>
  dialog.querySelectorAll('div.dh-roll-option-row').find(row => row.text().includes(text))!;

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); setRollFaces(sides => Promise.resolve(localFaces(sides))); });

/** The page's physical dice, answering every throw with `face(sides)` per die; returns the throws asked for. */
function throwDice(face: (sides: number) => number): number[][] {
  const throws: number[][] = [];
  setRollFaces(async sides => { throws.push([...sides]); return sides.map(face); });
  return throws;
}

describe('Experience cost replacement and refund', () => {
  const SWAP = 'test-experience-swap-card';
  const REFUND = 'test-experience-refund-card';
  const wizard = (c: CharacterSheet) => {
    c.features = [{ source: 'Subclass', ...feature(SWAP) }, { source: 'Subclass', ...feature(REFUND) }] as CharacterSheet['features'];
    c.experiences = [{ name: 'Trail', mod: 2 }];
  };

  it('a replacement marks a Stress instead of spending Hope and doubles the Experience; the refund returns it on its minimum', async () => {
    const swap = feature(SWAP);
    const cost = swap.automation.rules[0].steps.find(step => step.type === 'experienceCost') as Extract<Step, { type: 'experienceCost' }>;
    const refundStep = feature(REFUND).automation.rules[0].steps[0] as Extract<Step, { type: 'experienceRefund' }>;
    for (const refunded of [true, false]) {
      const { body } = installFakeDom();
      const c = hero(wizard);
      const ui = render(c);
      const dialog = await traitDialog(body, ui.root, 'Agility');
      const adept = optionRow(dialog, swap.name);
      await adept.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      // The replacement needs an Experience.
      expect(dialog.buttons(ROLL())[0].disabled).toBe(true);
      expect(dialog.text()).toContain(rollCostBlocker(c, {}, 0, [cost] as never));
      await dialog.querySelector('button.dh-exp-add')!.click();
      await dialog.querySelector('.popup-menu')!.buttons().find(item => item.text().includes('Trail'))!.click();
      await settle();
      // The refund die is thrown physically before the roll is sent: highest faces refund, ones do not.
      const throws = throwDice(sides => refunded ? sides : 1);
      await dialog.buttons(ROLL())[0].click();
      await settle();
      expect(ui.rolls).toHaveLength(1);
      expect(throws).toEqual([[...refundStep.diceText.matchAll(/(\d*)d(\d+)/gi)].flatMap(m =>
        Array.from({ length: Number(m[1] || 1) }, () => Number(m[2])))]);
      const refund = ui.rolls[0].contributions!.find(part => part.notes?.some(note => note.label === sharedText('roll.note.experienceCost')))!;
      expect(refund.label).toMatch(new RegExp(`^${feature(REFUND).name}: ${refundStep.diceText} = [1-6]$`));
      expect(refund.notes).toEqual([{ label: sharedText('roll.note.experienceCost'),
        impact: sharedText(refunded ? 'roll.note.experienceRefunded' : 'roll.note.experienceSpent', { resource: sharedPlural('track.stress', 1) }) }]);
      // The Experience counts twice.
      expect(ui.rolls[0].contributions!.some(part => part.label.includes('Trail') && part.expression === String(2 * cost.multiplier!))).toBe(true);
      // The card lists the replacement option, then the Experience with the Stress it cost (nothing once refunded).
      expect(ui.rolls[0].usedOptions!.at(-1)).toEqual({ name: 'Trail', ...!refunded && { costs: [{ kind: 'stress', amount: 1 }] },
        rollSource: { name: 'Trail', text: '+2', source: sharedText('chat.roll.used.experienceSource') } });
      expect(ui.rolls[0].usedOptions).toHaveLength(2);
    }
  });
});

describe('options that use up an item', () => {
  const potion = (qty: number) => (c: CharacterSheet) => {
    const found = entry('consumables', 'test-option-draught');
    c.inventory = [{ name: found.name, note: '', type: 'consumable', qty, automation: found.automation }] as CharacterSheet['inventory'];
  };

  it('sends the option\'s bonus on an Instinct roll and commits the used item', async () => {
    const { body } = installFakeDom();
    const c = hero(potion(1));
    const ui = render(c);
    const dialog = await traitDialog(body, ui.root, 'Instinct');
    await optionRow(dialog, entry('consumables', 'test-option-draught').name).querySelector('input[type="checkbox"]')!.toggle(true);
    await settle();
    expect(dialog.buttons(ROLL())[0].disabled).toBe(false);
    await dialog.buttons(ROLL())[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    expect(ui.commit).toHaveBeenCalledOnce();
    expect(ui.commit.mock.calls[0][0].runs.flatMap(run => run.result.operations).map(op => op.type)).toContain('consumeItem');
    // The card lists the item with how many are left.
    expect(ui.rolls[0].usedOptions).toEqual([expect.objectContaining({ costs: [{ kind: 'item', amount: 1, left: 0 }] })]);
  });
});

describe('inline amounts', () => {
  const TOKENS = 'test-token-bonus-card';
  const seaborne = (c: CharacterSheet) => {
    c.heritage = [{ source: 'Community', ...feature(TOKENS) }] as CharacterSheet['heritage'];
    // The tokens are a shared pool, held in the sheet's resources.
    c.resources = { 'test-tokens': 2 };
  };

  it('keeps the amount within the tokens held and spends the chosen tokens for the bonus', async () => {
    const { body } = installFakeDom();
    const c = hero(seaborne);
    const ui = render(c);
    const dialog = await traitDialog(body, ui.root, 'Agility');
    const row = optionRow(dialog, feature(TOKENS).name);
    const request = feature(TOKENS).automation.rules[1].steps[0] as Extract<Step, { type: 'requestAmount' }>;
    await row.querySelector('input[type="checkbox"]')!.toggle(true);
    await settle();
    const amount = row.querySelectorAll('input').find(input => input.type === 'number')!;
    expect([amount.min, amount.max]).toEqual(['1', '2']);
    // A typed amount beyond the tokens held is clamped to them.
    amount.value = '3';
    await amount.dispatch('change');
    await settle();
    expect(amount.value).toBe('2');
    expect(dialog.text()).not.toContain(sharedText('blocked.chooseAmount', { label: request.prompt, min: 1, max: 2 }));
    await dialog.buttons(ROLL())[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    expect(ui.rolls[0].contributions!.some(part => part.expression === '2')).toBe(true);
    expect(ui.commit.mock.calls[0][0].runs[0].result.operations).toContainEqual(expect.objectContaining({ type: 'spend', amount: 2 }));
    expect(ui.rolls[0].usedOptions).toEqual([expect.objectContaining({ costs: [{ kind: 'resource', amount: 2, label: 'Test tokens' }] })]);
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
      const throws = throwDice(() => 2);
      const dialog = await traitDialog(body, ui.root, 'Agility');
      await optionRow(dialog, 'Omen').querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      void dialog.buttons(ROLL())[0].click();
      await settle();
      expect(ui.rolls).toHaveLength(1);
      const prompt = openDialog(body)!;
      expect(prompt.text()).toContain('Omen');
      // The confirm dialog's own Cancel (dialogs.ts) beside the retry button of the texts.
      await prompt.buttons(retry ? sharedText('v2sheet.retryButton') : 'Cancel')[0].click();
      await settle();
      expect(ui.commit).toHaveBeenCalledTimes(retry ? 2 : 1);
      expect(ui.rolls).toHaveLength(1);
      // A retry replays the table result the first attempt drew, without throwing the table die again.
      if (retry) expect(ui.commit.mock.calls[1][0].runs[0].result.operations)
        .toEqual(ui.commit.mock.calls[0][0].runs[0].result.operations);
      expect(throws).toEqual([[2]]);
    }
  });
});
