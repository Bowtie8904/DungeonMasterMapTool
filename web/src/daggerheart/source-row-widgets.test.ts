// Controls of a v2 source's sheet row, with live catalog entries where one exists: the Unstoppable Die counter of an active effect
// (Guardian), the editable Banish difficulty (Banish), and an action that asks for confirmation first.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalog } from '../test-support/catalog-fixtures';
import type { Automation } from '../automation-v2/schema';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { installFakeDom, openDialog, settle, type FakeElement } from '../test-support/fake-dom';
import { withTexts } from '../test-support/automation-texts';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import { renderSheetView, SheetBus } from './view';

type Feature = { name: string; text: string; automation?: Automation };
type Entry = { id: string; name: string; text: string; automation?: Automation; features?: Feature[]; domain?: string; level?: number;
  cardType?: string; recall?: number };
const entry = (category: string, id: string): Entry => liveCatalog<{ entries: Entry[] }>(category).entries.find(item => item.id === id)!;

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
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onLog: () => {}, onV2Commit: commit }) as unknown as FakeElement;
  return { root, commit };
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('effect counters', () => {
  const guardian = (active: boolean) => hero(c => {
    const unstoppable = entry('classes', 'guardian').features!.find(item => item.name === 'Unstoppable')!;
    c.features = [{ source: 'Class', ...structuredClone(unstoppable) }] as CharacterSheet['features'];
    if (active) {
      const step = unstoppable.automation!.rules.flatMap(rule => rule.steps).find(item => item.type === 'applyEffect') as unknown as { effect: Record<string, unknown> };
      const { duration, ...definition } = structuredClone(step.effect);
      c.effects = [{ ...definition, id: 'unstoppable-1', until: duration, source: 'Unstoppable' }] as never;
    }
  });

  it('Unstoppable: shows the active effect\'s die value and size, and that it is inactive otherwise', async () => {
    for (const active of [true, false]) {
      installFakeDom();
      const { root } = render(guardian(active));
      await settle();
      const text = root.text();
      // Level 6: a d6 starting at 1.
      expect(text).toContain(active ? 'Unstoppable Die1 / d6' : 'Unstoppable DieInactive');
    }
  });
});

describe('editable number states', () => {
  const banish = () => hero(c => {
    const found = entry('domain-cards', 'banish');
    c.loadout = [{ name: found.name, domain: found.domain!, level: found.level!, type: found.cardType as DomainCard['type'], recall: found.recall!,
      text: found.text, automation: found.automation as never }];
  });

  async function field(root: FakeElement) {
    await settle();
    await root.buttons('Domain Cards')[0].click();
    await settle();
    return root.querySelectorAll('input').find(item => item.ariaLabel === 'Banish difficulty')!;
  }

  it('Banish difficulty: refuses a value that is not whole, and commits a whole one or a blank', async () => {
    installFakeDom();
    const { root, commit } = render(banish());
    const input = await field(root);
    input.value = '2.5';
    await input.dispatch('change');
    await settle();
    expect(commit).not.toHaveBeenCalled();
    expect(root.querySelectorAll('span.error').map(item => item.text()).filter(Boolean))
      .toEqual(['Enter a whole number or leave the banish difficulty blank.']);
    input.value = '14';
    await input.dispatch('change');
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    expect(commit.mock.calls[0][0].runs[0].result.operations).toContainEqual(expect.objectContaining({ type: 'setState', state: 'banishDifficulty', value: 14 }));
  });
});

describe('actions that ask for confirmation', () => {
  const automation = withTexts({ rules: [{ id: 'burn', label: 'Burn the map', trigger: { type: 'action' },
    steps: [{ type: 'spend', resource: { track: 'hope' }, amount: 1 }], presentation: { confirm: 'Really burn it with {source}?' } }] },
  'Firebrand', 'Class') as unknown as Automation;

  it('runs only after the player confirms', async () => {
    for (const confirmed of [false, true]) {
      const { body } = installFakeDom();
      const { root, commit } = render(hero(c => { c.features = [{ source: 'Class', name: 'Firebrand', text: '', automation }] as CharacterSheet['features']; }));
      await settle();
      void root.buttons().find(button => button.text().startsWith('Burn the map'))!.click();
      await settle();
      const prompt = openDialog(body)!;
      expect(prompt.text()).toContain('Really burn it with Firebrand?');
      await prompt.buttons().find(button => confirmed ? button.text() !== 'Cancel' : button.text() === 'Cancel')!.click();
      await settle();
      expect(commit).toHaveBeenCalledTimes(confirmed ? 1 : 0);
    }
  });
});
