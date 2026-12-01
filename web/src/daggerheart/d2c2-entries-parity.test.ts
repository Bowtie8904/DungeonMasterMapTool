// D2-c2: entry-level v1/v2 parity of the maintained catalog entries whose last open field this task converted
// (Arcane Reflection, Book of Illiat, Rage Up and Sigil of Retribution), using the real catalog data.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { loadCatalogSources } from '../automation-v2/catalog';
import { FakeElement, installFakeDom, openDialog, settle } from '../automation-v2/test-dom';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type DomainCard } from './data';
import type { Automation } from './engine';
import { renderSheetView, SheetBus, type RollRequest } from './view';

type Sheet = ReturnType<typeof emptyCharacter>;
interface Spell { name: string; text: string; automation?: Automation }
interface Entry { id: string; name: string; domain: string; level: number; cardType: string; recall: number; text: string;
  automation?: Automation; spells?: Spell[] }

const file = fileURLToPath(new URL('../../../dmmap-daggerheart/domain-cards.json', import.meta.url));
const catalog = JSON.parse(readFileSync(file, 'utf8')) as { entries: Entry[] };
const entryOf = (id: string): Entry => catalog.entries.find(entry => entry.id === id)!;

const converted = (automation: Automation): Automation => convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards',
  entries: [{ id: 'host', name: 'Host', automation }] }).entries[0].automation as unknown as Automation;

function character(entry: Entry, version: 1 | 2): Sheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.level = 3;
  c.hope.on = 4; c.stress.on = 2; c.hope.slots = 6; c.stress.slots = 6;
  c.proficiency.on = 2;
  c.traits.find(trait => trait.name === 'Strength')!.mod = 3;
  const pick = (automation?: Automation) => automation && (version === 1 ? structuredClone(automation) : converted(structuredClone(automation)));
  const card = { name: entry.name, level: entry.level, domain: entry.domain, type: entry.cardType, recall: entry.recall, text: entry.text,
    automation: pick(entry.automation), ...entry.spells && { spells: entry.spells.map(spell => ({ ...spell, automation: pick(spell.automation) })) } };
  c.loadout = [card as unknown as DomainCard];
  c.activeWeapons.push({ name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: '1d8', hands: 1, tier: 1 });
  return c;
}

function render(c: Sheet) {
  const rolls: RollRequest[] = [];
  const logs: Array<[string, unknown]> = [];
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  const bus = new SheetBus();
  const root = renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, onLog: (text, source) => logs.push([text, source]),
    onV2Commit: commit, supportsRollMultipliers: () => true, supportsBrawlerRolls: () => true }) as unknown as FakeElement;
  return { root, rolls, logs, commit, bus };
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

const summary = (request: RollRequest | undefined) => request && { label: request.label, source: request.source, expression: request.expression,
  rollSource: request.rollSource, contributions: request.contributions?.map(part => [part.label, part.expression, part.notes]) };

/** Net Hope and Stress change plus the used-up uses: v1 mutates the sheet, v2 hands its operations to the host commit. */
function net(c: Sheet, before: number[], commit: ReturnType<typeof render>['commit'], version: 1 | 2) {
  if (version === 1) return { hope: c.hope.on - before[0], stress: c.stress.on - before[1], uses: Object.keys(c.usage ?? {}).length };
  const result = { hope: 0, stress: 0, uses: 0 };
  for (const op of commit.mock.calls.flatMap(call => call[0].runs).flatMap(run => run.result.operations)) {
    const ref = op.resource as { track?: string; resource?: { track?: string } } | undefined;
    const track = ref?.track ?? ref?.resource?.track;
    if (op.type === 'spend' && typeof op.amount === 'number' && (track === 'hope' || track === 'stress'))
      result[track] += track === 'hope' ? -op.amount : op.amount;
    if (op.type === 'use') result.uses++;
  }
  return result;
}

async function playAction(id: string, button: string, amount: string, version: 1 | 2) {
  const { body } = installFakeDom();
  const c = character(entryOf(id), version);
  expect(syncAutomationState(c)).toBeUndefined();
  const before = [c.hope.on, c.stress.on];
  const ui = render(c);
  await settle();
  await ui.root.buttons('Domain Cards')[0].click();
  await settle();
  const control = ui.root.buttons().find(candidate => candidate.text().startsWith(button))!;
  const state = [control.text(), control.disabled, control.title];
  void control.click();
  await settle();
  const dialog = openDialog(body)!;
  const input = dialog.querySelector('input')!;
  const shown = { text: dialog.text(), input: [input.type, input.ariaLabel, input.min, input.max, input.value] };
  input.value = amount;
  await dialog.buttons(/ and roll$/.test(dialog.text()) ? dialog.querySelectorAll('button').at(-1)!.text() : 'Continue')[0].click();
  await settle();
  return { state, shown, rolls: ui.rolls.map(summary), logs: ui.logs, net: net(c, before, ui.commit, version), closed: openDialog(body) === undefined };
}

describe('D2-c2 maintained entries completed by the resource-roll and option conversions', () => {
  it.each(['arcane-reflection', 'book-of-illiat', 'rage-up', 'sigil-of-retribution'])('%s converts completely', id => {
    const entry = entryOf(id);
    const { legacy } = loadCatalogSources({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards', entries: [entry] });
    expect(legacy).toEqual([]);
  });

  it('plays Arcane Reflection (an untyped Hope roll) identically in v1 and v2', async () => {
    const v1 = await playAction('arcane-reflection', 'Roll Hope dice', '3', 1);
    const v2 = await playAction('arcane-reflection', 'Roll Hope dice', '3', 2);
    expect(v2).toEqual(v1);
    expect(v1.rolls[0]).toMatchObject({ label: 'Arcane Reflection: roll Hope dice', source: 'card:Arcane Reflection', expression: '3d6' });
    expect(v1.net).toEqual({ hope: -3, stress: 0, uses: 0 });
    expect(v1.logs).toEqual([]);
    expect(v1.closed).toBe(true);
  });

  it('plays Book of Illiat\'s Arcane Barrage (Hope dice, once per rest) identically in v1 and v2', async () => {
    const v1 = await playAction('book-of-illiat', 'Arcane Barrage', '2', 1);
    const v2 = await playAction('book-of-illiat', 'Arcane Barrage', '2', 2);
    expect(v2).toEqual(v1);
    expect(v1.rolls[0]).toMatchObject({ label: 'Arcane Barrage damage', source: 'damage,magicdamage,spelldamage', expression: '2d6' });
    expect(v1.net).toEqual({ hope: -2, stress: 0, uses: 1 });
    expect(v1.logs).toEqual([]);
  });

  it('keeps Arcane Barrage blocked at zero Hope like the rest of its Hope-funded siblings (documented difference for Hope dice)', async () => {
    const states: unknown[][] = [];
    for (const version of [1, 2] as const) {
      installFakeDom();
      const c = character(entryOf('book-of-illiat'), version);
      c.hope.on = 0;
      expect(syncAutomationState(c)).toBeUndefined();
      const ui = render(c);
      await settle();
      await ui.root.buttons('Domain Cards')[0].click();
      await settle();
      const control = ui.root.buttons().find(candidate => candidate.text().startsWith('Arcane Barrage'))!;
      states.push([control.disabled, control.title]);
    }
    expect(states).toEqual([[false, ''], [true, 'Not enough hope']]);
  });

  it('plays Rage Up (linked damage scaled by the chosen uses) identically in v1 and v2', async () => {
    for (const quantity of ['1', '2']) {
      const runs: unknown[] = [];
      for (const version of [1, 2] as const) {
        const { body } = installFakeDom();
        const c = character(entryOf('rage-up'), version);
        expect(syncAutomationState(c)).toBeUndefined();
        const before = [c.hope.on, c.stress.on];
        const ui = render(c);
        await settle();
        await ui.root.buttons('Equipment')[0].click();
        await settle();
        await ui.root.buttons().find(button => button.text().startsWith('Attack '))!.click();
        await settle();
        const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
        const row = dialog.querySelector('div.dh-roll-option-row')!;
        const rowText = row.text();
        await row.querySelector('input[type="checkbox"]')!.toggle(true);
        const amount = row.querySelector('input[type="number"]')!;
        amount.value = quantity;
        await amount.dispatch('input');
        await settle();
        await dialog.buttons('Roll to chat')[0].click();
        await settle();
        runs.push({ rowText, request: summary(ui.rolls[0]), net: net(c, before, ui.commit, version) });
      }
      expect(runs[1]).toEqual(runs[0]);
      const { request } = runs[0] as { request: { source: string } };
      expect(request.source.split(',')).toContain(`linkedDamage:${Number(quantity) * 6}`);
    }
  });

  it.each([3, 1])('plays Sigil of Retribution\'s pool roll identically in v1 and v2 with %i dice', async pool => {
    const runs: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(entryOf('sigil-of-retribution'), version);
      c.resources = { retribution: pool };
      expect(syncAutomationState(c)).toBeUndefined();
      const ui = render(c);
      await settle();
      expect(ui.bus.damage?.('Sword')).toBe(true);
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const row = dialog.querySelector('div.dh-roll-option-row')!;
      const rowText = row.text();
      await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      const preview = dialog.querySelectorAll('div.muted').map(node => node.text()).find(text => /\d+d\d+/.test(text));
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      let left = c.resources.retribution;
      if (version === 2) for (const op of ui.commit.mock.calls.flatMap(call => call[0].runs).flatMap(run => run.result.operations))
        if (typeof op.after === 'number' && (op.resource as { resource?: { resource?: string } } | undefined)?.resource?.resource === 'retribution') left = op.after;
      runs.push({ rowText, preview, request: summary(ui.rolls[0]), left });
    }
    expect(runs[1]).toEqual(runs[0]);
    expect((runs[0] as { request: { expression: string } }).request.expression).toBe(`2d8+${pool}d8`);
    expect((runs[0] as { left: number }).left).toBe(0);
  });
});
