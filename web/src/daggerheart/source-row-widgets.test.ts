// Controls of an automation source's sheet row, with test catalog cards: the counter die of an active effect
// (`presentation.effectCounters`), an editable number state (`presentation.stateFields`), and an action that asks for confirmation first.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { testEntry } from '../test-support/test-catalogs';
import type { Automation } from '../automation/schema';
import type { CommitRequest } from './automation/surfaces';
import { installFakeDom, openDialog, settle, type FakeElement } from '../test-support/fake-dom';
import { withTexts } from '../test-support/automation-texts';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import { sharedText } from './text-catalog';
import { renderSheetView, SheetBus } from './view';

type Presentation = { effectCounters?: { label: string; effect: string }[]; stateFields?: { state: string; label: string }[] };
type Entry = { id: string; name: string; text: string; automation: Automation & { presentation: Presentation }; domain: string; level: number;
  cardType: string; recall: number };
const card = (id: string): Entry => testEntry<Entry>('domain-cards', id);
const loadoutCard = (found: Entry): DomainCard => ({ name: found.name, domain: found.domain, level: found.level, type: found.cardType as DomainCard['type'],
  recall: found.recall, text: found.text, automation: found.automation as never });

function hero(setup: (c: CharacterSheet) => void): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.level = 6;
  c.hope.on = 4; c.hope.slots = 6; c.stress.on = 0; c.stress.slots = 6;
  setup(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function render(c: CharacterSheet) {
  const commit = vi.fn(async (_request: CommitRequest) => true);
  const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onLog: () => {}, onCommit: commit }) as unknown as FakeElement;
  return { root, commit };
}

async function cardsPage(root: FakeElement) {
  await settle();
  await root.buttons(sharedText('sheet.tab.cards'))[0].click();
  await settle();
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('effect counters', () => {
  const found = card('test-effect-counter-card');
  const counter = found.automation.presentation.effectCounters![0];
  const withCard = (active: boolean) => hero(c => {
    c.loadout = [loadoutCard(found)];
    if (active) {
      const step = found.automation.rules.flatMap(rule => rule.steps).find(item => item.type === 'applyEffect') as unknown as { effect: Record<string, unknown> };
      const { duration, ...definition } = structuredClone(step.effect);
      c.effects = [{ ...definition, id: 'counter-1', until: duration, source: found.name }] as never;
    }
  });

  it('shows the active effect\'s die value and size, and that it is inactive otherwise', async () => {
    for (const active of [true, false]) {
      installFakeDom();
      const { root } = render(withCard(active));
      await cardsPage(root);
      const output = root.querySelectorAll('output').find(item => item.ariaLabel === counter.label)!;
      // The counter starts at its declared initial 1; its size is d6 at level 6.
      expect(output.text()).toBe(active ? sharedText('effectCounter.value', { amount: 1, dice: 'd6' }) : sharedText('effectCounter.inactive'));
    }
  });
});

describe('editable number states', () => {
  const found = card('test-number-state-card');
  const field = found.automation.presentation.stateFields![0];

  it('refuses a value that is not whole, and commits a whole one or a blank', async () => {
    installFakeDom();
    const { root, commit } = render(hero(c => { c.loadout = [loadoutCard(found)]; }));
    await cardsPage(root);
    const input = root.querySelectorAll('input').find(item => item.ariaLabel === field.label)!;
    input.value = '2.5';
    await input.dispatch('change');
    await settle();
    expect(commit).not.toHaveBeenCalled();
    expect(root.querySelectorAll('span.error').map(item => item.text()).filter(Boolean))
      .toEqual([sharedText('widgets.stateField.wholeOrBlank', { label: field.label.toLowerCase() })]);
    input.value = '14';
    await input.dispatch('change');
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    expect(commit.mock.calls[0][0].runs[0].result.operations).toContainEqual(expect.objectContaining({ type: 'setState', state: field.state, value: 14 }));
    input.value = '';
    await input.dispatch('change');
    await settle();
    expect(commit).toHaveBeenCalledTimes(2);
    expect(commit.mock.calls[1][0].runs[0].result.operations).toContainEqual(expect.objectContaining({ type: 'setState', state: field.state }));
  });
});

describe('actions that ask for confirmation', () => {
  const automation = withTexts({ rules: [{ id: 'burn', label: 'Test Burn', trigger: { type: 'action' },
    steps: [{ type: 'spend', resource: { track: 'hope' }, amount: 1 }], presentation: { confirm: 'Confirm {source}?' } }] },
  'Test Firebrand', 'Class') as unknown as Automation & { rules: Array<{ texts: { button: string } }> };

  it('runs only after the player confirms', async () => {
    for (const confirmed of [false, true]) {
      const { body } = installFakeDom();
      const { root, commit } = render(hero(c => { c.features = [{ source: 'Class', name: 'Test Firebrand', text: '', automation }] as CharacterSheet['features']; }));
      await settle();
      void root.buttons().find(button => button.text().includes(automation.rules[0].texts.button))!.click();
      await settle();
      const prompt = openDialog(body)!;
      expect(prompt.text()).toContain('Confirm Test Firebrand?');
      // The confirmation dialog's own chrome (dialogs.ts), not a catalog text.
      const cancel = 'Cancel';
      await prompt.buttons().find(button => confirmed ? button.text() !== cancel : button.text() === cancel)!.click();
      await settle();
      expect(commit).toHaveBeenCalledTimes(confirmed ? 1 : 0);
    }
  });
});
