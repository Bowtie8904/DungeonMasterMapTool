// D2-a: gates that v1 only checks in actionBlocker show a disabled row (with the same message, in v1's order against
// uses and costs); gates that v1 filters on stay hidden. Compared v1 against v2 on the real sheet and roll dialog.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { rollTriggerViews, type V2CommitRequest } from '../automation-v2/surfaces';
import { rollTriggerButton } from '../automation-v2/widgets';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import type { Category } from '../automation-v2/schema';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter } from './data';
import { actionBlocker, availableRollTriggers, type Automation, type RollTrigger } from './engine';
import { postedRoll } from './v2-sheet';
import { rollButtons, type RollButtonHost } from './rollbuttons';
import { renderSheetView, SheetBus, type RollRequest } from './view';

type Sheet = ReturnType<typeof emptyCharacter>;
type Apply = (c: Sheet) => void;
interface State { label: string; apply: Apply; message: string | null }
type Kind = 'action' | 'option' | 'trigger';
/** `hides`: the kinds where v1 filters the row out when the gate fails (it is disabled otherwise). */
interface Gate { name: string; fields: Record<string, unknown>; extra?: Partial<Automation>; hides: Kind[]; states: State[] }

const converted = (automation: Automation, category: Category = 'classes'): Automation =>
  convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category,
    entries: [{ id: 'ward', name: 'Ward', automation }] }).entries[0].automation as unknown as Automation;

const effect = (name: string) => ({ id: `e-${name}`, name, kind: 'buff' as const, until: 'manual' as const });
const POOL = { resources: [{ id: 'charge', label: 'Charge', initial: 0, max: 3 }] };
const GATES: Gate[] = [
  { name: 'requiresZeroHope', fields: { requiresZeroHope: true }, hides: [], states: [
    { label: 'Hope', apply: c => { c.hope.on = 2; }, message: 'Requires zero Hope' }, { label: 'no Hope', apply: c => { c.hope.on = 0; }, message: null }] },
  { name: 'minimumHope', fields: { minimumHope: 2 }, hides: [], states: [
    { label: 'one Hope', apply: c => { c.hope.on = 1; }, message: 'Not enough Hope' }, { label: 'two Hope', apply: c => { c.hope.on = 2; }, message: null }] },
  { name: 'loadoutDomain', fields: { loadoutDomain: { domain: 'Blade', min: 1 } }, hides: ['option', 'trigger'], states: [
    { label: 'no card', apply: () => undefined, message: 'Requires more matching domain cards in the active loadout' },
    { label: 'a Blade card', apply: c => { c.loadout = [{ name: 'Slash', level: 1, domain: 'Blade', type: 'Ability', recall: 0, text: '' }]; }, message: null }] },
  { name: 'requiresFeature', fields: { requiresFeature: 'Needed' }, hides: ['action', 'option'], states: [
    { label: 'missing', apply: () => undefined, message: 'Required feature is not available' },
    { label: 'present', apply: c => { c.features.push({ source: 'Class', name: 'Needed', text: '' }); }, message: null }] },
  { name: 'excludesFeature', fields: { excludesFeature: 'Rival' }, hides: ['option'], states: [
    { label: 'rival present', apply: c => { c.features.push({ source: 'Class', name: 'Rival', text: '' }); }, message: 'This option has been replaced by another feature' },
    { label: 'no rival', apply: () => undefined, message: null }] },
  { name: 'requiresEffect', fields: { requiresEffect: 'Focus' }, hides: ['option', 'trigger'], states: [
    { label: 'no effect', apply: () => undefined, message: 'Required effect is not active' },
    { label: 'effect', apply: c => { c.effects.push(effect('Focus')); }, message: null }] },
  { name: 'excludesEffect', fields: { excludesEffect: 'Dazed' }, hides: ['option'], states: [
    { label: 'effect', apply: c => { c.effects.push(effect('Dazed')); }, message: 'Effect is already active' },
    { label: 'no effect', apply: () => undefined, message: null }] },
  { name: 'requiresResource', fields: { requiresResource: 'charge' }, extra: POOL, hides: ['option', 'trigger'], states: [
    { label: 'empty', apply: c => { c.resources = { charge: 0 }; }, message: 'Requires Charge' },
    { label: 'charged', apply: c => { c.resources = { charge: 2 }; }, message: null }] },
  { name: 'resourceEmpty', fields: { resourceEmpty: 'charge' }, extra: POOL, hides: ['option', 'trigger'], states: [
    { label: 'charged', apply: c => { c.resources = { charge: 2 }; }, message: 'Only while Charge is empty' },
    { label: 'empty', apply: c => { c.resources = { charge: 0 }; }, message: null }] },
];

function sheet(automation: Automation, version: 1 | 2, apply: Apply): Sheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4; c.stress.on = 2; c.stress.slots = 6;
  c.features = [{ source: 'Class', name: 'Ward', text: '', automation: version === 1 ? automation : converted(automation) }];
  apply(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function render(c: Sheet) {
  const rolls: RollRequest[] = [];
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return true; },
    onV2Commit: commit }) as unknown as FakeElement;
  return { root, rolls, commit };
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

const ACTION = { id: 'use', label: 'Use Ward', steps: [{ resource: 'hope', op: 'gain', amount: 1 }] };
const withAction = (fields: Record<string, unknown>, extra: Partial<Automation> = {}): Automation =>
  ({ ...extra, actions: [{ ...ACTION, ...fields }] } as unknown as Automation);

describe('D2-a gates on sheet actions: disabled with the same message', () => {
  it.each(GATES.flatMap(gate => gate.states.map(state => [gate.name, state.label, gate, state] as const)))('%s: %s', async (_n, _l, gate, state) => {
    const seen: unknown[] = [];
    for (const version of [2] as Array<1 | 2>) {
      installFakeDom();
      const c = sheet(withAction(gate.fields, gate.extra), version, state.apply);
      const ui = render(c);
      await settle();
      const button = ui.root.buttons().find(candidate => candidate.text().startsWith('Use Ward'));
      if (state.message !== null && gate.hides.includes('action')) { expect(button, `v${version} hides`).toBeUndefined(); seen.push(null); continue; }
      seen.push({ disabled: button!.disabled, title: button!.title });
      expect(button!.disabled, `v${version}`).toBe(state.message !== null);
      if (state.message !== null) expect(button!.title, `v${version}`).toContain(state.message);
    }
    expect(seen[0]).toMatchSnapshot();
  });

  it('keeps v1 order: the gate message outranks an unpayable cost, and the cost shows once the gate passes', async () => {
    for (const [hope, message] of [[0, 'Not enough Hope'], [2, 'Not enough free STRESS']] as const) {
      const seen: unknown[] = [];
      for (const version of [2] as Array<1 | 2>) {
        installFakeDom();
        const c = sheet(withAction({ minimumHope: 2, cost: { stress: 3 } }), version, sheetCharacter => {
          sheetCharacter.hope.on = hope === 0 ? 1 : hope; sheetCharacter.stress.slots = 6; sheetCharacter.stress.on = 6;
        });
        const ui = render(c);
        await settle();
        const button = ui.root.buttons().find(candidate => candidate.text().startsWith('Use Ward'))!;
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
      const auto = { ...withAction({ requiresZeroHope: true }), uses: { max: 1, per: 'longRest' as const } } as Automation;
      const c = sheet(auto, version, sheetCharacter => { sheetCharacter.hope.on = 3; });
      const ui = render(c);
      await settle();
      const button = ui.root.buttons().find(candidate => candidate.text().startsWith('Use Ward'))!;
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
        const c = sheet(withAction({ requiresFeature: 'Lineage' }), version, sheetCharacter => {
          if (where !== 'features') sheetCharacter.heritage = [{ source: 'Ancestry', name: 'Lineage', text: '' }];
          if (where !== 'heritage') sheetCharacter.features.push({ source: 'Class', name: 'Lineage', text: '' });
        });
        const ui = render(c);
        await settle();
        seen.push(ui.root.buttons().some(candidate => candidate.text().startsWith('Use Ward')));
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
const withOption = (fields: Record<string, unknown>, extra: Partial<Automation> = {}): Automation =>
  ({ ...extra, rollOptions: [{ id: 'o', label: 'Boost', roll: 'action', value: 1, ...fields }] } as unknown as Automation);

describe('D2-a gates on roll options', () => {
  it.each(GATES.flatMap(gate => gate.states.map(state => [gate.name, state.label, gate, state] as const)))('%s: %s', async (_n, _l, gate, state) => {
    // v1 filters most gates out of an option list (no row); the Hope gates leave a disabled row.
    const disables = !gate.hides.includes('option');
    const seen: unknown[] = [];
    for (const version of [2] as Array<1 | 2>) {
      const { rows } = await optionRows(withOption(gate.fields, gate.extra), version, state.apply);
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
      const { rows } = await optionRows(withOption({ minimumHope: 3, cost: { stress: 9 } }), version, c => { c.hope.on = 1; });
      seen.push(rows);
      expect(rows[0].message).toBe('Not enough Hope');
    }
    expect(seen[0]).toMatchSnapshot();
  });
});

const POSTED: RollMessage = { id: 1, ts: 1, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Attack', expression: '1d12+1d12',
  rolls: [7, 5], total: 12, source: 'attack,action', ref: 'r1' };

describe('D2-a gates on roll triggers', () => {
  it.each(GATES.flatMap(gate => gate.states.map(state => [gate.name, state.label, gate, state] as const)))('%s: %s', async (_n, _l, gate, state) => {
    // v1 filters loadoutDomain, requiresEffect, requiresResource and resourceEmpty out of the trigger list and only disables the rest.
    const hides = gate.hides.includes('trigger');
    const trigger = { id: 't', label: 'React', on: 'attack' as const, ...gate.fields } as unknown as RollTrigger;
    const auto = { ...gate.extra, rollTriggers: [trigger] } as Automation;
    const v1 = sheet(auto, 1, state.apply);
    const listed = availableRollTriggers(v1, { source: 'attack,action', hope: 7, fear: 5, total: 12, kind: 'duality' });
    installFakeDom();
    const v2 = sheet(auto, 2, state.apply);
    const posted = postedRoll(v2, POSTED)!;
    const views = await rollTriggerViews(sheetContext(v2), sheetSources(v2).sources, posted.roll, posted.meta, () => ({ actor: v2.name }));
    expect(views.length).toBe(listed.length);
    if (state.message !== null && hides) { expect(listed).toHaveLength(0); return; }
    expect(listed).toHaveLength(1);
    const blocked = actionBlocker(v1, listed[0].key, listed[0].automation, listed[0].trigger);
    expect(blocked).toBe(state.message);
    expect(views[0].blocker).toBe(state.message ?? undefined);
    const button = rollTriggerButton(views[0], async () => undefined) as unknown as FakeElement;
    expect(button.disabled).toBe(state.message !== null);
    if (state.message !== null) expect(button.title).toContain(state.message);
  });
});

let rollCounter = 100;
/** The after-roll button of the rolled actor's sheet as the chat card renders it: v1 through rollButtons, v2 through the sheet bus. */
async function renderedTrigger(auto: Automation, version: 1 | 2, apply: Apply) {
  // The chat card caches its buttons per roll, so every render is a roll of its own.
  const message: RollMessage = { ...POSTED, id: ++rollCounter, actorId: 'actor-b', fromId: 'player-b' };
  const c = sheet(auto, version, apply);
  if (version === 1) {
    installFakeDom();
    const host: RollButtonHost = { actorIds: () => ['actor-b'], playerId: 'player-b', targetActors: () => [],
      sheet: async () => ({ character: c, bus: new SheetBus(), save: Object.assign(() => undefined, { flush: async () => undefined }) }),
      send: () => true, log: () => undefined, toast: () => undefined };
    const box = rollButtons(message, host) as unknown as FakeElement;
    await settle();
    const button = box.querySelectorAll('button')[0];
    return button && { disabled: button.disabled, detail: `${button.title} ${button.getAttribute('data-chat-action-detail') ?? ''}` };
  }
  installFakeDom();
  const bus = new SheetBus();
  renderSheetView({ character: c, bus, onRoll: () => true, onV2Commit: async () => true });
  await settle();
  const [action] = await bus.v2RollActions!(message);
  const button = action && (action.element as unknown as FakeElement).querySelectorAll('button')[0];
  return button && { disabled: button.disabled, detail: button.title };
}

describe('D2-a rendered chat trigger buttons', () => {
  it.each(GATES.flatMap(gate => gate.states.map(state => [gate.name, state.label, gate, state] as const)))('%s: %s', async (_n, _l, gate, state) => {
    const trigger = { id: 't', label: 'React', on: 'attack' as const, ...gate.fields } as unknown as RollTrigger;
    const auto = { ...gate.extra, rollTriggers: [trigger] } as Automation;
    const v1 = await renderedTrigger(auto, 1, state.apply);
    const v2 = await renderedTrigger(auto, 2, state.apply);
    if (state.message !== null && gate.hides.includes('trigger')) { expect(v1).toBeUndefined(); expect(v2).toBeUndefined(); return; }
    expect(v1, 'v1 renders a button').toBeDefined();
    expect(v2, 'v2 renders a button').toBeDefined();
    expect(v2!.disabled).toBe(v1!.disabled);
    expect(v1!.disabled).toBe(state.message !== null);
    if (state.message !== null) { expect(v1!.detail).toContain(state.message); expect(v2!.detail).toContain(state.message); }
  });
});

describe('D2-a gate order against uses and costs', () => {
  const used = (c: Sheet) => { c.usage['feat:Ward'] = { used: 1, per: 'longRest' }; };
  const SOURCE_USES = { uses: { max: 1, per: 'longRest' as const } };

  it('options: the Hope gate outranks a used-up source limit, and the limit shows once the gate passes', async () => {
    for (const [hope, message] of [[1, 'Not enough Hope'], [3, 'No uses left until a rest']] as const) {
      const seen: unknown[] = [];
      for (const version of [2] as Array<1 | 2>) {
        const { rows } = await optionRows(withOption({ minimumHope: 2 }, SOURCE_USES), version, c => { c.hope.on = hope; used(c); });
        seen.push(rows);
        expect(rows[0].message, `v${version}`).toBe(message);
      }
      expect(seen[0]).toMatchSnapshot();
    }
  });

  it('options: the Hope gate outranks an unpayable cost, and the cost shows once the gate passes', async () => {
    for (const [hope, message] of [[1, 'Not enough Hope'], [3, 'Not enough free STRESS']] as const) {
      const seen: unknown[] = [];
      for (const version of [2] as Array<1 | 2>) {
        const { rows } = await optionRows(withOption({ ...hope === 1 ? { requiresZeroHope: true } : { minimumHope: 2 }, cost: { stress: 9 } }), version, c => { c.hope.on = hope === 1 ? 1 : 3; });
        seen.push(rows);
        expect(rows[0].message, `v${version}`).toBe(hope === 1 ? 'Requires zero Hope' : message);
      }
      expect(seen[0]).toMatchSnapshot();
    }
  });

  it('triggers: a gate outranks both a used-up limit and an unpayable cost, as in v1 (a used-up trigger is hidden in v1)', async () => {
    for (const hope of [1, 3]) {
      const trigger = { id: 't', label: 'React', on: 'attack' as const, minimumHope: 2, cost: { stress: 9 } };
      const auto = { rollTriggers: [trigger] } as unknown as Automation;
      const v1 = await renderedTrigger(auto, 1, c => { c.hope.on = hope; });
      const v2 = await renderedTrigger(auto, 2, c => { c.hope.on = hope; });
      expect(v2!.disabled).toBe(v1!.disabled);
      expect(v1!.detail).toContain(hope === 1 ? 'Not enough Hope' : 'Not enough free STRESS');
      expect(v2!.detail).toContain(hope === 1 ? 'Not enough Hope' : 'Not enough free STRESS');
    }
    const limited = { ...SOURCE_USES, rollTriggers: [{ id: 't', label: 'React', on: 'attack' as const, minimumHope: 2 }] } as unknown as Automation;
    const v1 = await renderedTrigger(limited, 1, c => { c.hope.on = 1; used(c); });
    const v2 = await renderedTrigger(limited, 2, c => { c.hope.on = 1; used(c); });
    expect(v1).toBeUndefined();
    expect(v2).toBeUndefined();
  });
});
