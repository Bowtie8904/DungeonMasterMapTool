import { describe, expect, it } from 'vitest';
import { liveCatalogText } from '../test-support/catalog-fixtures';
import { assignInstanceIds, hasUnassignedSourceRow, readAutomationState } from './automation-state';
import { cardFrom, type CompendiumEntry, type CompendiumFile } from './compendium';
import { emptyCharacter } from './data';
import { subclassesOf, type RulesData } from './rules';
import { applyTestingBuild } from './testing';

const CATEGORIES = ['ancestries', 'armor', 'classes', 'communities', 'consumables', 'domain-cards', 'items', 'transformations', 'weapons'];
const liveFiles = CATEGORIES.map(category => JSON.parse(liveCatalogText(category)) as CompendiumFile);
const entry = (files: CompendiumFile[], category: string, id: string): CompendiumEntry =>
  structuredClone(files.find(file => file.category === category)!.entries.find(item => item.id === id)!);
const isV2 = (automation: unknown) => typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');

describe('a Copycat card borrowing a v2 card', () => {
  it('counts as a row the render must give an instance ID before the derived values', () => {
    const c = emptyCharacter('Copier');
    const surge = entry(liveFiles, 'domain-cards', 'full-surge');
    c.loadout = [{ name: 'Copycat', domain: 'Midnight', type: 'Ability', level: 1, recall: 0, text: '',
      borrowedCard: { card: cardFrom(surge, c) } } as never];
    expect(hasUnassignedSourceRow(c)).toBe(true);
    assignInstanceIds(c);
    expect(hasUnassignedSourceRow(c)).toBe(false);
    // A borrowed card without rules automation is no such row.
    const plain = entry(liveFiles, 'domain-cards', 'full-surge');
    delete plain.automation;
    c.loadout[0].borrowedCard!.card = cardFrom(plain, c);
    delete c.loadout[0].instanceId;
    expect(hasUnassignedSourceRow(c)).toBe(false);
  });
});

describe('reapplying a testing build on the live catalogs', () => {
  const file = (category: string) => liveFiles.find(item => item.category === category)!.entries;
  const data: RulesData = { classes: file('classes'), ancestries: file('ancestries'), communities: file('communities'),
    weapons: file('weapons'), armor: file('armor'), consumables: file('consumables'), cards: file('domain-cards'),
    items: file('items'), transformations: file('transformations') };

  it('keeps each retained row\'s instance ID and v2 state, and no new row inherits old state', () => {
    const c = Object.assign(emptyCharacter('Tester'), { testingCharacter: true as const });
    const build = { className: 'Wizard', subclass: subclassesOf(data, 'Wizard')[0], stage: 'foundation' as const, level: 1,
      ancestry: 'Earthkin', community: data.communities[0].name, multiclasses: [] };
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
