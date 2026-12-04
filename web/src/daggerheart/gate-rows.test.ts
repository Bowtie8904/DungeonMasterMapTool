// Gates of actions, roll options and roll triggers: some show a disabled row with their message (ranked against uses and
// costs), others hide the row while they fail. Checked on the real sheet and roll dialog. The automation of each case is frozen
// in test-support/fixtures/daggerheart/gate-rows.json: `<kind> <gate>` for the gate table, a descriptive key for the other cases.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { sheetContext, sheetSources } from './automation/dispatch';
import { rollTriggerViews, type CommitRequest } from './automation/surfaces';
import { rollTriggerButton } from './automation/widgets';
import { FakeElement, installFakeDom, settle } from '../test-support/fake-dom';
import type { Automation } from '../automation/schema';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter } from './data';
import { postedRoll } from './sheet/posted-roll';
import { renderSheetView, SheetBus, type RollRequest } from './view';
import { sharedPlural, sharedText } from './text-catalog';
import FIXTURES from '../test-support/fixtures/daggerheart/gate-rows.json';

type Sheet = ReturnType<typeof emptyCharacter>;
type Apply = (c: Sheet) => void;
interface State { label: string; apply: Apply; message: string | null }
type Kind = 'action' | 'option' | 'trigger';
/**
 * `name`: the gate (its fixtures are `action <name>`, `option <name>` and `trigger <name>`, the class feature "Ward" with one
 * gated row); `hides`: the kinds that leave the row out while the gate fails (it is disabled otherwise).
 */
interface Gate { name: string; hides: Kind[]; states: State[] }

/** The frozen automation of the class feature "Ward" for one case. */
function fixture(name: string): Automation {
  const automation = (FIXTURES as Record<string, unknown>)[name];
  if (!automation) throw new Error(`Missing fixture ${name}`);
  return structuredClone(automation) as Automation;
}

/** The blocker of an unpayable Stress cost and of a used-up once-per-long-rest limit (texts.json `blocked.*`). */
const notEnoughStress = () => sharedText('blocked.notEnoughFree', { resource: sharedPlural('track.stress', 2) });
const noUsesLongRest = () => sharedText('blocked.noUses.longRest');

const effect = (name: string) => ({ id: `e-${name}`, name, kind: 'buff' as const, until: 'manual' as const });
const GATES: Gate[] = [
  { name: 'requiresZeroHope', hides: [], states: [
    { label: 'Hope', apply: c => { c.hope.on = 2; }, message: 'Requires zero Hope' }, { label: 'no Hope', apply: c => { c.hope.on = 0; }, message: null }] },
  { name: 'minimumHope', hides: [], states: [
    { label: 'one Hope', apply: c => { c.hope.on = 1; }, message: 'Not enough Hope' }, { label: 'two Hope', apply: c => { c.hope.on = 2; }, message: null }] },
  { name: 'loadoutDomain', hides: ['option', 'trigger'], states: [
    { label: 'no card', apply: () => undefined, message: 'Requires more matching domain cards in the active loadout' },
    { label: 'a Blade card', apply: c => { c.loadout = [{ name: 'Slash', level: 1, domain: 'Blade', type: 'Ability', recall: 0, text: '' }]; }, message: null }] },
  { name: 'requiresFeature', hides: ['action', 'option'], states: [
    { label: 'missing', apply: () => undefined, message: 'Required feature is not available' },
    { label: 'present', apply: c => { c.features.push({ source: 'Class', name: 'Needed', text: '' }); }, message: null }] },
  { name: 'excludesFeature', hides: ['option'], states: [
    { label: 'rival present', apply: c => { c.features.push({ source: 'Class', name: 'Rival', text: '' }); }, message: 'This option has been replaced by another feature' },
    { label: 'no rival', apply: () => undefined, message: null }] },
  { name: 'requiresEffect', hides: ['option', 'trigger'], states: [
    { label: 'no effect', apply: () => undefined, message: 'Required effect is not active' },
    { label: 'effect', apply: c => { c.effects.push(effect('Focus')); }, message: null }] },
  { name: 'excludesEffect', hides: ['option'], states: [
    { label: 'effect', apply: c => { c.effects.push(effect('Dazed')); }, message: 'Effect is already active' },
    { label: 'no effect', apply: () => undefined, message: null }] },
  { name: 'requiresResource', hides: ['option', 'trigger'], states: [
    { label: 'empty', apply: c => { c.resources = { charge: 0 }; }, message: 'Requires Charge' },
    { label: 'charged', apply: c => { c.resources = { charge: 2 }; }, message: null }] },
  { name: 'resourceEmpty', hides: ['option', 'trigger'], states: [
    { label: 'charged', apply: c => { c.resources = { charge: 2 }; }, message: 'Only while Charge is empty' },
    { label: 'empty', apply: c => { c.resources = { charge: 0 }; }, message: null }] },
];

function sheet(automation: Automation, _version: 1 | 2, apply: Apply): Sheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4; c.stress.on = 2; c.stress.slots = 6;
  c.features = [{ source: 'Class', name: 'Ward', text: '', automation }];
  apply(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function render(c: Sheet) {
  const rolls: RollRequest[] = [];
  const commit = vi.fn(async (_request: CommitRequest) => true);
  const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return true; },
    onCommit: commit }) as unknown as FakeElement;
  return { root, rolls, commit };
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });


describe('gates on sheet actions: disabled with the same message', () => {
  it.each(GATES.flatMap(gate => gate.states.map(state => [gate.name, state.label, gate, state] as const)))('%s: %s', async (_n, _l, gate, state) => {
    const seen: unknown[] = [];
    for (const version of [2] as Array<1 | 2>) {
      installFakeDom();
      const c = sheet(fixture(`action ${gate.name}`), version, state.apply);
      const ui = render(c);
      await settle();
      const button = ui.root.buttons().find(candidate => candidate.text().includes('Use Ward'));
      if (state.message !== null && gate.hides.includes('action')) { expect(button, `v${version} hides`).toBeUndefined(); seen.push(null); continue; }
      seen.push({ disabled: button!.disabled, title: button!.title });
      expect(button!.disabled, `v${version}`).toBe(state.message !== null);
      if (state.message !== null) expect(button!.title, `v${version}`).toContain(state.message);
    }
    expect(seen[0]).toMatchSnapshot();
  });

  it('keeps v1 order: the gate message outranks an unpayable cost, and the cost shows once the gate passes', async () => {
    for (const [hope, message] of [[0, 'Not enough Hope'], [2, notEnoughStress()]] as const) {
      const seen: unknown[] = [];
      for (const version of [2] as Array<1 | 2>) {
        installFakeDom();
        const c = sheet(fixture('action minimumHope 2, Stress cost 3'), version, sheetCharacter => {
          sheetCharacter.hope.on = hope === 0 ? 1 : hope; sheetCharacter.stress.slots = 6; sheetCharacter.stress.on = 6;
        });
        const ui = render(c);
        await settle();
        const button = ui.root.buttons().find(candidate => candidate.text().includes('Use Ward'))!;
        seen.push({ disabled: button.disabled, title: button.title });
        expect(button.title).toContain(message);
      }
      expect(seen[0]).toMatchSnapshot();
    }
  });

  it('keeps v1 order against a used-up source limit', async () => {
    const seen: unknown[] = [];
    for (const version of [2] as Array<1 | 2>) {
      installFakeDom();
      const auto = fixture('action requiresZeroHope, one use per long rest');
      const c = sheet(auto, version, sheetCharacter => { sheetCharacter.hope.on = 3; });
      const ui = render(c);
      await settle();
      const button = ui.root.buttons().find(candidate => candidate.text().includes('Use Ward'))!;
      seen.push({ disabled: button.disabled, title: button.title });
      expect(button.title).toContain('Requires zero Hope');
    }
    expect(seen[0]).toMatchSnapshot();
  });

  it('hides an action whose requiresFeature is only a heritage feature, as v1 reads the sheet feature list alone', async () => {
    for (const where of ['heritage', 'features', 'both'] as const) {
      const seen: unknown[] = [];
      for (const version of [2] as Array<1 | 2>) {
        installFakeDom();
        const c = sheet(fixture('action requiresFeature Lineage'), version, sheetCharacter => {
          if (where !== 'features') sheetCharacter.heritage = [{ source: 'Ancestry', name: 'Lineage', text: '' }];
          if (where !== 'heritage') sheetCharacter.features.push({ source: 'Class', name: 'Lineage', text: '' });
        });
        const ui = render(c);
        await settle();
        seen.push(ui.root.buttons().some(candidate => candidate.text().includes('Use Ward')));
      }
      expect(seen[0], where).toMatchSnapshot();
      expect(seen[0], where).toBe(where !== 'heritage');
    }
  });
});

async function optionRows(automation: Automation, version: 1 | 2, apply: Apply) {
  const { body } = installFakeDom();
  const c = sheet(automation, version, apply);
  const ui = render(c);
  await settle();
  await ui.root.querySelector('div.trait')!.click();
  await settle();
  const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
  return { dialog, ui, rows: dialog.querySelectorAll('div.dh-roll-option-row').map(row => {
    const box = row.querySelector('input[type="checkbox"]')!;
    return { text: row.text(), disabled: box.disabled, checked: box.checked, message: row.querySelector('small.error')?.text() ?? null };
  }) };
}

describe('gates on roll options', () => {
  it.each(GATES.flatMap(gate => gate.states.map(state => [gate.name, state.label, gate, state] as const)))('%s: %s', async (_n, _l, gate, state) => {
    // Most gates leave an option out of the list (no row); the Hope gates leave a disabled row.
    const disables = !gate.hides.includes('option');
    const seen: unknown[] = [];
    for (const version of [2] as Array<1 | 2>) {
      const { rows } = await optionRows(fixture(`option ${gate.name}`), version, state.apply);
      seen.push(rows);
      if (state.message === null) expect(rows.map(row => row.disabled)).toEqual([false]);
      else if (disables) expect(rows.map(row => [row.disabled, row.message])).toEqual([[true, state.message]]);
      else expect(rows).toEqual([]);
    }
    expect(seen[0]).toMatchSnapshot();
  });

  it('shows a Hope-blocked option behind a unpayable Stress cost with the Hope message first', async () => {
    const seen: unknown[] = [];
    for (const version of [2] as Array<1 | 2>) {
      const { rows } = await optionRows(fixture('option minimumHope 3, Stress cost 9'), version, c => { c.hope.on = 1; });
      seen.push(rows);
      expect(rows[0].message).toBe('Not enough Hope');
    }
    expect(seen[0]).toMatchSnapshot();
  });
});

const POSTED: RollMessage = { id: 1, ts: 1, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Attack', expression: '1d12+1d12',
  rolls: [7, 5], total: 12, source: 'attack,action', ref: 'r1' };

describe('gates on roll triggers', () => {
  it.each(GATES.flatMap(gate => gate.states.map(state => [gate.name, state.label, gate, state] as const)))('%s: %s', async (_n, _l, gate, state) => {
    // loadoutDomain, requiresEffect, requiresResource and resourceEmpty leave the trigger out of the list; the rest disable it.
    const hides = gate.hides.includes('trigger');
    const auto = fixture(`trigger ${gate.name}`);
    installFakeDom();
    const v2 = sheet(auto, 2, state.apply);
    const posted = postedRoll(v2, POSTED)!;
    const views = await rollTriggerViews(sheetContext(v2), sheetSources(v2).sources, posted.roll, posted.meta, () => ({ actor: v2.name }));
    if (state.message !== null && hides) { expect(views).toHaveLength(0); return; }
    expect(views).toHaveLength(1);
    expect(views[0].blocker).toBe(state.message ?? undefined);
    const button = rollTriggerButton(views[0], async () => undefined) as unknown as FakeElement;
    expect(button.disabled).toBe(state.message !== null);
    if (state.message !== null) expect(button.title).toContain(state.message);
  });
});

let rollCounter = 100;
/** The after-roll button of the rolled actor's sheet as the chat card renders it through the sheet bus. */
async function renderedTrigger(auto: Automation, apply: Apply) {
  // The chat card caches its buttons per roll, so every render is a roll of its own.
  const message: RollMessage = { ...POSTED, id: ++rollCounter, actorId: 'actor-b', fromId: 'player-b' };
  const c = sheet(auto, 2, apply);
  installFakeDom();
  const bus = new SheetBus();
  renderSheetView({ character: c, bus, onRoll: () => true, onCommit: async () => true });
  await settle();
  const [action] = await bus.rollActions!(message);
  const button = action && (action.element as unknown as FakeElement).querySelectorAll('button')[0];
  return button && { disabled: button.disabled, detail: button.title };
}

describe('rendered chat trigger buttons', () => {
  it.each(GATES.flatMap(gate => gate.states.map(state => [gate.name, state.label, gate, state] as const)))('%s: %s', async (_n, _l, gate, state) => {
    const v2 = await renderedTrigger(fixture(`trigger ${gate.name}`), state.apply);
    if (state.message !== null && gate.hides.includes('trigger')) { expect(v2).toBeUndefined(); return; }
    expect(v2, 'v2 renders a button').toBeDefined();
    expect(v2!.disabled).toBe(state.message !== null);
    if (state.message !== null) expect(v2!.detail).toContain(state.message);
  });
});

describe('gate order against uses and costs', () => {
  const used = (c: Sheet) => { c.usage['feat:Ward'] = { used: 1, per: 'longRest' }; };

  it('options: the Hope gate outranks a used-up source limit, and the limit shows once the gate passes', async () => {
    for (const [hope, message] of [[1, 'Not enough Hope'], [3, noUsesLongRest()]] as const) {
      const seen: unknown[] = [];
      for (const version of [2] as Array<1 | 2>) {
        const { rows } = await optionRows(fixture('option minimumHope 2, one use per long rest'), version, c => { c.hope.on = hope; used(c); });
        seen.push(rows);
        expect(rows[0].message, `v${version}`).toBe(message);
      }
      expect(seen[0]).toMatchSnapshot();
    }
  });

  it('options: the Hope gate outranks an unpayable cost, and the cost shows once the gate passes', async () => {
    for (const [hope, message] of [[1, 'Not enough Hope'], [3, notEnoughStress()]] as const) {
      const seen: unknown[] = [];
      for (const version of [2] as Array<1 | 2>) {
        const { rows } = await optionRows(fixture(hope === 1 ? 'option requiresZeroHope, Stress cost 9' : 'option minimumHope 2, Stress cost 9'), version, c => { c.hope.on = hope === 1 ? 1 : 3; });
        seen.push(rows);
        expect(rows[0].message, `v${version}`).toBe(hope === 1 ? 'Requires zero Hope' : message);
      }
      expect(seen[0]).toMatchSnapshot();
    }
  });

  it('triggers: a gate outranks an unpayable cost, and a used-up trigger is hidden', async () => {
    for (const hope of [1, 3]) {
      const v2 = await renderedTrigger(fixture('trigger minimumHope 2, Stress cost 9'), c => { c.hope.on = hope; });
      expect(v2!.disabled).toBe(true);
      expect(v2!.detail).toContain(hope === 1 ? 'Not enough Hope' : notEnoughStress());
    }
    const v2 = await renderedTrigger(fixture('trigger minimumHope 2, one use per long rest'), c => { c.hope.on = 1; used(c); });
    expect(v2).toBeUndefined();
  });
});
