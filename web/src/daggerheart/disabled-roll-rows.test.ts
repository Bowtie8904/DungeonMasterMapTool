// Roll option and trigger rows that a leading `require` step blocks (an amount minimum, a resource roll, a Spellcast roll or
// Spellcast dice, rest/downtime timing): the roll panel shows each as a disabled row with the step's message; the rest of the row
// stays as it was. The automation of each scenario is frozen in test-support/fixtures/daggerheart/disabled-roll-rows.json, keyed by its name.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { sheetContext, sheetSources } from './automation/dispatch';
import { rollTriggerViews, type CommitRequest } from './automation/surfaces';
import { rollTriggerButton } from './automation/widgets';
import { FakeElement, installFakeDom, settle } from '../test-support/fake-dom';
import type { Automation, Rule } from '../automation/schema';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter } from './data';
import { sharedText } from './text-catalog';
import { notEnoughTrackText } from './texts';
import { postedRoll } from './sheet/posted-roll';
import { renderSheetView, SheetBus, type RollRequest } from './view';
import FIXTURES from '../test-support/fixtures/daggerheart/disabled-roll-rows.json';

type Sheet = ReturnType<typeof emptyCharacter>;

/** The frozen automation of a scenario; its texts are named as the sheet row "Ward" (a class feature, origin "Class") shows them. */
function fixture(name: string): Automation {
  const automation = (FIXTURES as Record<string, unknown>)[name];
  if (!automation) throw new Error(`Missing fixture ${name}`);
  return structuredClone(automation) as Automation;
}

function render(c: Sheet) {
  const rolls: RollRequest[] = [];
  const commit = vi.fn(async (_request: CommitRequest) => true);
  const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return true; },
    onCommit: commit }) as unknown as FakeElement;
  return { root, rolls, commit };
}

interface Scenario {
  name: string;
  /** Sheet states to play: the first is expected to block, the last to allow, unless `always` is set. */
  states: Array<{ label: string; apply: (c: Sheet) => void; blocked: string | null }>;
}

const spellcastTrait = (c: Sheet, mod: number | undefined) => {
  const trait = c.traits.find(item => item.name === 'Knowledge')!;
  if (mod === undefined) trait.spellcast = false; else { trait.spellcast = true; trait.mod = mod; }
};

const SCENARIOS: Scenario[] = [
  { name: 'selectAmount (default minimum 1) on Hope',
    states: [{ label: 'no Hope', apply: c => { c.hope.on = 0; }, blocked: 'Not enough Hope' },
      { label: 'some Hope', apply: c => { c.hope.on = 3; }, blocked: null }] },
  { name: 'selectAmount minimum 2 on Stress',
    states: [{ label: 'one free', apply: c => { c.stress.slots = 6; c.stress.on = 5; }, blocked: 'Not enough free Stress' },
      { label: 'two free', apply: c => { c.stress.slots = 6; c.stress.on = 4; }, blocked: null }] },
  { name: 'selectAmount on a source resource',
  states: [{ label: 'empty', apply: c => { c.resources = { tokens: 0 }; }, blocked: 'Not enough Tokens' },
    { label: 'stocked', apply: c => { c.resources = { tokens: 2 }; }, blocked: null }] },
  { name: 'selectAmount minimum 0 is a no-op',
    states: [{ label: 'no Hope', apply: c => { c.hope.on = 0; }, blocked: null }] },
  { name: 'resourceRoll on Hope',
    states: [{ label: 'no Hope', apply: c => { c.hope.on = 0; }, blocked: 'Not enough Hope' },
      { label: 'some Hope', apply: c => { c.hope.on = 2; }, blocked: null }] },
  { name: 'resourceRoll on Stress',
    states: [{ label: 'full Stress', apply: c => { c.stress.slots = 6; c.stress.on = 6; }, blocked: 'Not enough free Stress' },
      { label: 'free Stress', apply: c => { c.stress.slots = 6; c.stress.on = 3; }, blocked: null }] },
  { name: 'resourceRoll beside selectAmount uses the selectAmount resource and minimum',
  states: [{ label: 'one Hope', apply: c => { c.hope.on = 1; c.stress.on = 6; c.stress.slots = 6; }, blocked: 'Not enough Hope' },
    { label: 'Hope but full Stress', apply: c => { c.hope.on = 2; c.stress.on = 6; c.stress.slots = 6; }, blocked: null }] },
  { name: 'a Spellcast actionRoll',
    states: [{ label: 'no Spellcast trait', apply: c => spellcastTrait(c, undefined), blocked: 'No Spellcast trait is available' },
      { label: 'a Spellcast trait worth 0', apply: c => spellcastTrait(c, 0), blocked: null },
      { label: 'a Spellcast trait worth 2', apply: c => spellcastTrait(c, 2), blocked: null }] },
  { name: 'a non-Spellcast actionRoll is a no-op',
    states: [{ label: 'no Spellcast trait', apply: c => spellcastTrait(c, undefined), blocked: null }] },
  { name: 'a sendRoll of Spellcast dice',
    states: [{ label: 'no Spellcast trait', apply: c => spellcastTrait(c, undefined), blocked: 'Requires a positive Spellcast trait to roll dice' },
      { label: 'a Spellcast trait worth 0', apply: c => spellcastTrait(c, 0), blocked: 'Requires a positive Spellcast trait to roll dice' },
      { label: 'a Spellcast trait worth 2', apply: c => spellcastTrait(c, 2), blocked: null }] },
  { name: 'a plain sendRoll is a no-op',
    states: [{ label: 'no Spellcast trait', apply: c => spellcastTrait(c, undefined), blocked: null }] },
  { name: 'rest timing',
    states: [{ label: 'any sheet', apply: () => undefined, blocked: 'Choose this move in the rest dialog' }] },
  { name: 'downtime timing',
    states: [{ label: 'any sheet', apply: () => undefined, blocked: 'Choose this move in the rest dialog' }] },
  { name: 'action timing is a no-op',
    states: [{ label: 'any sheet', apply: () => undefined, blocked: null }] },
  { name: 'the amount blocker outranks an unpayable cost',
    states: [{ label: 'no Hope and full Stress', apply: c => { c.hope.on = 0; c.stress.slots = 6; c.stress.on = 6; }, blocked: 'Not enough Hope' },
      { label: 'Hope but full Stress', apply: c => { c.hope.on = 2; c.stress.slots = 6; c.stress.on = 6; }, blocked: notEnoughTrackText('stress') }] },
];

function sheet(automation: Automation, apply: (c: Sheet) => void): Sheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4; c.stress.on = 2; c.stress.slots = 6;
  c.features = [{ source: 'Class', name: 'Ward', text: '', automation }];
  apply(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('disabled roll option rows', () => {
  it.each(SCENARIOS.flatMap(scenario => scenario.states.map(state => [scenario.name, state.label, scenario, state] as const)))(
    '%s: %s', async (_name, _label, scenario, state) => {
      {
        const version = 2;
        const { body } = installFakeDom();
        const c = sheet(fixture(scenario.name), state.apply);
        const ui = render(c);
        await settle();
        await ui.root.querySelector('div.trait')!.click();
        await settle();
        const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
        const row = dialog.querySelector('div.dh-roll-option-row')!;
        const box = row.querySelector('input[type="checkbox"]')!;
        const transcript: Record<string, unknown> = { text: row.text(), disabled: box.disabled, checked: box.checked,
          message: row.querySelector('small.error')?.text() ?? null };
        if (!box.disabled) {
          await box.toggle(true);
          await settle();
          vi.spyOn(Math, 'random').mockReturnValue(0);
          await dialog.buttons(sharedText('rollDialog.go'))[0].click();
          await settle();
          vi.restoreAllMocks();
          transcript.request = ui.rolls[0] && { expression: ui.rolls[0].expression,
            contributions: ui.rolls[0].contributions?.map(part => [part.label, part.expression]) };
        }
        expect(transcript.disabled, `v${version} disabled`).toBe(state.blocked !== null);
        if (state.blocked !== null) expect(transcript.message, `v${version} message`).toBe(state.blocked);
        else expect(ui.rolls, `v${version} sends`).toHaveLength(1);
      }
    });

  it('keeps a blocked row out of the roll even when it is the only default', async () => {
    {
      const { body } = installFakeDom();
      const c = sheet(fixture('a blocked default option'), sheetCharacter => { sheetCharacter.hope.on = 0; });
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const box = dialog.querySelector('div.dh-roll-option-row')!.querySelector('input[type="checkbox"]')!;
      expect([box.disabled, box.checked]).toEqual([true, false]);
      expect(dialog.buttons(sharedText('rollDialog.go'))[0].disabled).toBe(false);
    }
  });

  it('shows a disabled button and the rest-dialog message for a rest or downtime roll trigger', async () => {
    for (const timing of ['rest', 'downtime'] as const) {
      const auto = fixture(`roll trigger with ${timing} timing`);
      installFakeDom();
      const v2 = sheet(auto, () => undefined);
      const message: RollMessage = { id: 1, ts: 1, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Attack', expression: '1d12+1d12',
        rolls: [7, 5], total: 12, source: 'attack,action', ref: 'r1' };
      const posted = postedRoll(v2, message)!;
      const [view] = await rollTriggerViews(sheetContext(v2), sheetSources(v2).sources, posted.roll, posted.meta, () => ({ actor: v2.name }));
      expect(view.blocker).toBe('Choose this move in the rest dialog');
      const button = rollTriggerButton(view, async () => undefined) as unknown as FakeElement;
      expect(button.disabled).toBe(true);
      expect(button.title).toContain('Choose this move in the rest dialog');
      const plain = (automation: Automation) => (automation as unknown as { rules: Rule[] }).rules[0];
      expect(plain(auto).steps[0]).toEqual({ type: 'require', when: false, unavailable: 'Choose this move in the rest dialog' });
    }
  });

  it('shows an action-timing roll trigger as a plain trigger with no blocker', async () => {
    installFakeDom();
    const auto = fixture('roll trigger with action timing');
    const c = sheet(auto, () => undefined);
    const message: RollMessage = { id: 1, ts: 1, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Attack', expression: '1d12+1d12',
      rolls: [7, 5], total: 12, source: 'attack,action', ref: 'r1' };
    const posted = postedRoll(c, message)!;
    const [view] = await rollTriggerViews(sheetContext(c), sheetSources(c).sources, posted.roll, posted.meta, () => ({ actor: c.name }));
    expect(view.blocker).toBeUndefined();
  });
});
