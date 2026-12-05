import { describe, expect, it } from 'vitest';
import { testCatalog, testRulesData } from '../test-support/test-catalogs';
import { assignInstanceIds, hasUnassignedSourceRow, readAutomationState } from './automation-state';
import { cardFrom, type CompendiumEntry, type CompendiumFile } from './compendium';
import { emptyCharacter } from './data';
import { classEntries, subclassCard, subclassesOf, type RulesData } from './rules';
import { applyTestingBuild } from './testing';

const entry = (category: string, id: string): CompendiumEntry => testCatalog<CompendiumFile>(category).entries.find(item => item.id === id)!;
const isV2 = (automation: unknown) => typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');

describe('a Copycat card borrowing a v2 card', () => {
  it('counts as a row the render must give an instance ID before the derived values', () => {
    const c = emptyCharacter('Copier');
    // The borrowing row holds no rules of its own: only its borrowed card (a test card with rules) makes it a source row.
    const borrowed = entry('domain-cards', 'test-pool-card');
    expect(borrowed.automation).toBeDefined();
    c.loadout = [{ name: 'Test Borrowing Card', domain: 'Valor', type: 'Ability', level: 1, recall: 0, text: '',
      borrowedCard: { card: cardFrom(borrowed, c) } } as never];
    expect(hasUnassignedSourceRow(c)).toBe(true);
    assignInstanceIds(c);
    expect(hasUnassignedSourceRow(c)).toBe(false);
    // A borrowed card without rules automation is no such row.
    const plain = entry('domain-cards', 'test-pool-card');
    delete plain.automation;
    c.loadout[0].borrowedCard!.card = cardFrom(plain, c);
    delete c.loadout[0].instanceId;
    expect(hasUnassignedSourceRow(c)).toBe(false);
  });
});

describe('reapplying a testing build on the test catalogs', () => {
  const data: RulesData = testRulesData();

  it('keeps each retained row\'s instance ID and v2 state, and no new row inherits old state', () => {
    const c = Object.assign(emptyCharacter('Tester'), { testingCharacter: true as const });
    // A subclass with a specialization, so the later stage adds rows.
    const className = classEntries(data).find(cls => subclassesOf(data, cls.name).some(name => subclassCard(data, name, 'specialization')))!.name;
    const subclass = subclassesOf(data, className).find(name => subclassCard(data, name, 'specialization'))!;
    const build = { className, subclass, stage: 'foundation' as const, level: 1,
      ancestry: data.ancestries[0].name, community: data.communities[0].name, multiclasses: [] };
    applyTestingBuild(data, c, build);
    const rows = () => [...c.features, ...c.heritage, ...c.loadout];
    const v2Rows = rows().filter(row => isV2(row.automation));
    expect(v2Rows.length).toBeGreaterThan(1);
    // Mark state on every automation source of the first build: a probe counter each retained record must keep.
    const state = readAutomationState(c) ?? { version: 1, sources: {} };
    // A sheet with history: its rows hold IDs from a later point of the sequence, in another order.
    rows().forEach((row, i) => {
      const id = `${row.instanceId!.split('-')[0]}-${300 - i}`;
      if (state.sources[row.instanceId!]) { state.sources[id] = state.sources[row.instanceId!]; delete state.sources[row.instanceId!]; }
      row.instanceId = id;
    });
    c.nextInstanceId = 301;
    for (const row of v2Rows) state.sources[row.instanceId!] = { ...state.sources[row.instanceId!],
      source: state.sources[row.instanceId!]?.source ?? { kind: 'feature', name: row.name }, counters: { probe: { used: 1, per: 'rest' } } };
    c.automationState = state;
    const before = new Map(rows().map(row => [row.name, row.instanceId]));
    const oldKeys = new Set(Object.keys(state.sources));

    // The same build again, then a later stage that adds rows.
    for (const next of [build, { ...build, stage: 'specialization' as const, level: 5 }]) {
      applyTestingBuild(data, c, next);
      const after = readAutomationState(c)!;
      for (const row of rows()) {
        expect(row.instanceId, row.name).toBeTruthy();
        if (before.has(row.name)) {
          expect(row.instanceId, row.name).toBe(before.get(row.name));
          if (isV2(row.automation)) expect(after.sources[row.instanceId!]?.counters?.probe, row.name).toEqual({ used: 1, per: 'rest' });
        } else {
          expect(oldKeys.has(row.instanceId!), `${row.name} must not take an old state key`).toBe(false);
          expect(after.sources[row.instanceId!]?.counters?.probe, row.name).toBeUndefined();
        }
      }
      expect(new Set(rows().map(row => row.instanceId)).size).toBe(rows().length);
    }
  });
});
