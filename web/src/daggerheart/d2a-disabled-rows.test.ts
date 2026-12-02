// D2-a: roll option and trigger rows that v1 shows disabled with an actionBlocker message (selectAmount minimum,
// resourceRoll, Spellcast actionRoll and sendRoll dice, rest/downtime timing). v2 converts each to a leading `require`
// step that the roll panel shows as a disabled row with the same message; the rest of the row stays as it was.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { rollTriggerViews, type V2CommitRequest } from '../automation-v2/surfaces';
import { rollTriggerButton } from '../automation-v2/widgets';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import type { Category, Rule } from '../automation-v2/schema';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter } from './data';
import { actionBlocker, type Automation, type RollTrigger } from './engine';
import { postedRoll } from './v2-sheet';
import { renderSheetView, SheetBus, type RollRequest } from './view';

type Sheet = ReturnType<typeof emptyCharacter>;

function converted(automation: Automation, category: Category = 'classes'): Automation {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category,
    entries: [{ id: 'ward', name: 'Ward', automation }] }).entries[0].automation as unknown as Automation;
}

function render(c: Sheet) {
  const rolls: RollRequest[] = [];
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return true; },
    onV2Commit: commit }) as unknown as FakeElement;
  return { root, rolls, commit };
}

interface Scenario {
  name: string;
  automation: Automation;
  /** Sheet states to play: the first is expected to block, the last to allow, unless `always` is set. */
  states: Array<{ label: string; apply: (c: Sheet) => void; blocked: string | null }>;
}

const OPTION = { id: 'blocked', label: 'Blocked', roll: 'action' as const, value: 1 };
const withOption = (fields: Record<string, unknown>, extra: Partial<Automation> = {}): Automation =>
  ({ ...extra, rollOptions: [{ ...OPTION, ...fields }] } as unknown as Automation);
const spellcastTrait = (c: Sheet, mod: number | undefined) => {
  const trait = c.traits.find(item => item.name === 'Knowledge')!;
  if (mod === undefined) trait.spellcast = false; else { trait.spellcast = true; trait.mod = mod; }
};

const SCENARIOS: Scenario[] = [
  { name: 'selectAmount (default minimum 1) on Hope', automation: withOption({ selectAmount: { resource: 'hope', label: 'Hope to spend' } }),
    states: [{ label: 'no Hope', apply: c => { c.hope.on = 0; }, blocked: 'Not enough hope' },
      { label: 'some Hope', apply: c => { c.hope.on = 3; }, blocked: null }] },
  { name: 'selectAmount minimum 2 on Stress', automation: withOption({ selectAmount: { resource: 'stress', label: 'Stress', min: 2 } }),
    states: [{ label: 'one free', apply: c => { c.stress.slots = 6; c.stress.on = 5; }, blocked: 'Not enough stress' },
      { label: 'two free', apply: c => { c.stress.slots = 6; c.stress.on = 4; }, blocked: null }] },
  { name: 'selectAmount on a source resource', automation: withOption({ selectAmount: { resource: 'tokens', label: 'Tokens' } },
    { resources: [{ id: 'tokens', label: 'Tokens', initial: 0, max: 4 }] }),
  states: [{ label: 'empty', apply: c => { c.resources = { tokens: 0 }; }, blocked: 'Not enough tokens' },
    { label: 'stocked', apply: c => { c.resources = { tokens: 2 }; }, blocked: null }] },
  { name: 'selectAmount minimum 0 is a no-op', automation: withOption({ selectAmount: { resource: 'hope', label: 'Hope', min: 0 } }),
    states: [{ label: 'no Hope', apply: c => { c.hope.on = 0; }, blocked: null }] },
  { name: 'resourceRoll on Hope', automation: withOption({ resourceRoll: { resource: 'hope', sides: 6 } }),
    states: [{ label: 'no Hope', apply: c => { c.hope.on = 0; }, blocked: 'Not enough hope' },
      { label: 'some Hope', apply: c => { c.hope.on = 2; }, blocked: null }] },
  { name: 'resourceRoll on Stress', automation: withOption({ resourceRoll: { resource: 'stress', sides: 8, type: 'magic' } }),
    states: [{ label: 'full Stress', apply: c => { c.stress.slots = 6; c.stress.on = 6; }, blocked: 'Not enough stress' },
      { label: 'free Stress', apply: c => { c.stress.slots = 6; c.stress.on = 3; }, blocked: null }] },
  { name: 'resourceRoll beside selectAmount uses the selectAmount resource and minimum', automation:
    withOption({ resourceRoll: { resource: 'stress', sides: 6 }, selectAmount: { resource: 'hope', label: 'Hope', min: 2 } }),
  states: [{ label: 'one Hope', apply: c => { c.hope.on = 1; c.stress.on = 6; c.stress.slots = 6; }, blocked: 'Not enough hope' },
    { label: 'Hope but full Stress', apply: c => { c.hope.on = 2; c.stress.on = 6; c.stress.slots = 6; }, blocked: null }] },
  { name: 'a Spellcast actionRoll', automation: withOption({ actionRoll: { trait: 'spellcast' } }),
    states: [{ label: 'no Spellcast trait', apply: c => spellcastTrait(c, undefined), blocked: 'No Spellcast trait is available' },
      { label: 'a Spellcast trait worth 0', apply: c => spellcastTrait(c, 0), blocked: null },
      { label: 'a Spellcast trait worth 2', apply: c => spellcastTrait(c, 2), blocked: null }] },
  { name: 'a non-Spellcast actionRoll is a no-op', automation: withOption({ actionRoll: { trait: 'Instinct', attack: true } }),
    states: [{ label: 'no Spellcast trait', apply: c => spellcastTrait(c, undefined), blocked: null }] },
  { name: 'a sendRoll of Spellcast dice', automation: withOption({ sendRoll: { dice: '@spellcastd6', label: 'Zap' } }),
    states: [{ label: 'no Spellcast trait', apply: c => spellcastTrait(c, undefined), blocked: 'Requires a positive Spellcast trait to roll dice' },
      { label: 'a Spellcast trait worth 0', apply: c => spellcastTrait(c, 0), blocked: 'Requires a positive Spellcast trait to roll dice' },
      { label: 'a Spellcast trait worth 2', apply: c => spellcastTrait(c, 2), blocked: null }] },
  { name: 'a plain sendRoll is a no-op', automation: withOption({ sendRoll: { dice: '2d6', label: 'Zap' } }),
    states: [{ label: 'no Spellcast trait', apply: c => spellcastTrait(c, undefined), blocked: null }] },
  { name: 'rest timing', automation: withOption({ timing: 'rest' }),
    states: [{ label: 'any sheet', apply: () => undefined, blocked: 'Choose this move in the rest dialog' }] },
  { name: 'downtime timing', automation: withOption({ timing: 'downtime' }),
    states: [{ label: 'any sheet', apply: () => undefined, blocked: 'Choose this move in the rest dialog' }] },
  { name: 'action timing is a no-op', automation: withOption({ timing: 'action' }),
    states: [{ label: 'any sheet', apply: () => undefined, blocked: null }] },
  { name: 'the amount blocker outranks an unpayable cost', automation: withOption({ selectAmount: { resource: 'hope', label: 'Hope' }, cost: { stress: 2 } }),
    states: [{ label: 'no Hope and full Stress', apply: c => { c.hope.on = 0; c.stress.slots = 6; c.stress.on = 6; }, blocked: 'Not enough hope' },
      { label: 'Hope but full Stress', apply: c => { c.hope.on = 2; c.stress.slots = 6; c.stress.on = 6; }, blocked: 'Not enough free STRESS' }] },
];

function sheet(automation: Automation, version: 1 | 2, apply: (c: Sheet) => void): Sheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4; c.stress.on = 2; c.stress.slots = 6;
  c.features = [{ source: 'Class', name: 'Ward', text: '', automation: version === 1 ? automation : converted(automation) }];
  apply(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('D2-a disabled roll option rows', () => {
  it.each(SCENARIOS.flatMap(scenario => scenario.states.map(state => [scenario.name, state.label, scenario, state] as const)))(
    '%s: %s', async (_name, _label, scenario, state) => {
      const seen: unknown[] = [];
      for (const version of [1, 2] as const) {
        const { body } = installFakeDom();
        const c = sheet(scenario.automation, version, state.apply);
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
          await dialog.buttons('Roll to chat')[0].click();
          await settle();
          vi.restoreAllMocks();
          transcript.request = ui.rolls[0] && { expression: ui.rolls[0].expression,
            contributions: ui.rolls[0].contributions?.map(part => [part.label, part.expression]) };
        }
        seen.push(transcript);
        expect(transcript.disabled, `v${version} disabled`).toBe(state.blocked !== null);
        if (state.blocked !== null) expect(transcript.message, `v${version} message`).toBe(state.blocked);
        else expect(ui.rolls, `v${version} sends`).toHaveLength(1);
      }
      expect(seen[1]).toEqual(seen[0]);
    });

  it('keeps a blocked row out of the roll even when it is the only default', async () => {
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = sheet(withOption({ selectAmount: { resource: 'hope', label: 'Hope' }, defaultOn: true }), version, sheetCharacter => { sheetCharacter.hope.on = 0; });
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const box = dialog.querySelector('div.dh-roll-option-row')!.querySelector('input[type="checkbox"]')!;
      expect([box.disabled, box.checked]).toEqual([true, false]);
      expect(dialog.buttons('Roll to chat')[0].disabled).toBe(false);
    }
  });

  it('rejects the fields it does not model instead of dropping them', () => {
    const reject = (fields: Record<string, unknown>) => expect(() => converted(withOption(fields))).toThrow();
    // Gold is the coins core track (task N2): v1's blocker reads the whole coins, so the gold form converts.
    expect(() => converted(withOption({ selectAmount: { resource: 'gold', label: 'Gold' } }))).not.toThrow();
    reject({ selectAmount: { resource: 'hope' } });
    reject({ resourceRoll: { resource: 'hope', sides: 1 } });
    reject({ resourceRoll: { resource: 'mana', sides: 6 } });
    reject({ actionRoll: { trait: 'nope' } });
    reject({ sendRoll: { dice: '2d6' } });
    // Nothing sends an option's sendRoll, so any dice text is accepted.
    expect(() => converted(withOption({ sendRoll: { dice: '2d6+1', label: 'X' } }))).not.toThrow();
    expect(() => converted(withOption({ sendRoll: { dice: 'not dice', label: 'X' } }))).not.toThrow();
    reject({ timing: 'later' });
  });

  it('shows the same disabled button and message for a rest or downtime roll trigger as v1', async () => {
    for (const timing of ['rest', 'downtime'] as const) {
      const trigger = { id: 'late', label: 'Late', on: 'attack' as const, timing };
      const auto: Automation = { rollTriggers: [trigger] };
      const v1 = sheet(auto, 1, () => undefined);
      expect(actionBlocker(v1, 'k', auto, trigger as RollTrigger)).toBe('Choose this move in the rest dialog');
      installFakeDom();
      const v2 = sheet(auto, 2, () => undefined);
      const message: RollMessage = { id: 1, ts: 1, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Attack', expression: '1d12+1d12',
        rolls: [7, 5], total: 12, source: 'attack,action', ref: 'r1' };
      const posted = postedRoll(v2, message)!;
      const [view] = await rollTriggerViews(sheetContext(v2), sheetSources(v2).sources, posted.roll, posted.meta, () => ({ actor: v2.name }));
      expect(view.blocker).toBe('Choose this move in the rest dialog');
      const button = rollTriggerButton(view, async () => undefined) as unknown as FakeElement;
      expect(button.disabled).toBe(true);
      expect(button.title).toContain('Choose this move in the rest dialog');
      const plain = (automation: Automation) => (converted(automation) as unknown as { rules: Rule[] }).rules[0];
      expect(plain(auto).steps[0]).toEqual({ type: 'require', when: false, unavailable: 'Choose this move in the rest dialog' });
    }
  });

  it('converts an action-timing roll trigger to a plain trigger with no blocker', async () => {
    installFakeDom();
    const auto: Automation = { rollTriggers: [{ id: 'now', label: 'Now', on: 'attack', timing: 'action' }] };
    const c = sheet(auto, 2, () => undefined);
    const message: RollMessage = { id: 1, ts: 1, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Attack', expression: '1d12+1d12',
      rolls: [7, 5], total: 12, source: 'attack,action', ref: 'r1' };
    const posted = postedRoll(c, message)!;
    const [view] = await rollTriggerViews(sheetContext(c), sheetSources(c).sources, posted.roll, posted.meta, () => ({ actor: c.name }));
    expect(view.blocker).toBeUndefined();
  });
});
