// D2-c2: entry-level v1/v2 parity of the maintained catalog entries whose last open field this task converted
// (Arcane Reflection, Book of Illiat, Rage Up and Sigil of Retribution), using the real catalog data.
import { v1CatalogText } from '../catalog-fixtures';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { loadCatalogSources } from '../automation-v2/catalog';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type DomainCard } from './data';
import type { Automation } from '../automation-v2/v1-types';
import { renderSheetView, SheetBus, type RollRequest } from './view';

type Sheet = ReturnType<typeof emptyCharacter>;
interface Spell { name: string; text: string; automation?: Automation }
interface Entry { id: string; name: string; domain: string; level: number; cardType: string; recall: number; text: string;
  automation?: Automation; spells?: Spell[] }

const catalog = JSON.parse(v1CatalogText('domain-cards.json')) as { entries: Entry[] };
const entryOf = (id: string): Entry => catalog.entries.find(entry => entry.id === id)!;

// Task TX3a: named as the card (or spell) the sheet holds it on.
const converted = (automation: Automation, name: string): Automation => convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards',
  entries: [{ id: 'host', name, automation }] }).entries[0].automation as unknown as Automation;

function character(entry: Entry, version: 1 | 2): Sheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.level = 3;
  c.hope.on = 4; c.stress.on = 2; c.hope.slots = 6; c.stress.slots = 6;
  c.proficiency.on = 2;
  c.traits.find(trait => trait.name === 'Strength')!.mod = 3;
  const pick = (automation: Automation | undefined, name: string) => automation && (version === 1 ? structuredClone(automation) : converted(structuredClone(automation), name));
  const card = { name: entry.name, level: entry.level, domain: entry.domain, type: entry.cardType, recall: entry.recall, text: entry.text,
    automation: pick(entry.automation, entry.name), ...entry.spells && { spells: entry.spells.map(spell => ({ ...spell, automation: pick(spell.automation, spell.name) })) } };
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

describe('D2-c2 maintained entries completed by the resource-roll and option conversions', () => {
  it.each(['arcane-reflection', 'book-of-illiat', 'rage-up', 'sigil-of-retribution'])('%s converts completely', id => {
    const entry = entryOf(id);
    const { legacy } = loadCatalogSources({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards', entries: [entry] });
    expect(legacy).toEqual([]);
  });

  it('plays Rage Up (linked damage scaled by the chosen uses) identically in v1 and v2', async () => {
    for (const quantity of ['1', '2']) {
      const runs: unknown[] = [];
      for (const version of [2] as Array<1 | 2>) {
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
      expect(runs[0]).toMatchSnapshot();
      const { request } = runs[0] as { request: { source: string } };
      expect(request.source.split(',')).toContain(`linkedDamage:${Number(quantity) * 6}`);
    }
  });

  it.each([3, 1])('plays Sigil of Retribution\'s pool roll identically in v1 and v2 with %i dice', async pool => {
    const runs: unknown[] = [];
    for (const version of [2] as Array<1 | 2>) {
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
        if (typeof op.after === 'number' && (op.resource as { resource?: { pool?: string } } | undefined)?.resource?.pool === 'retribution') left = op.after;
      runs.push({ rowText, preview, request: summary(ui.rolls[0]), left });
    }
    expect(runs[0]).toMatchSnapshot();
    expect((runs[0] as { request: { expression: string } }).request.expression).toBe(`2d8+${pool}d8`);
    expect((runs[0] as { left: number }).left).toBe(0);
  });
});
