// Task N1: saved-value migration of shared pools from the legacy `resources` map into the sharing source's generic
// record, its round trip, visible migration failures, and the ownerless core tracks (scars, permanentHp) that stay
// first-class sheet fields. Contract: docs/AUTOMATION_V2_SCHEMA.md, "Shared and cross-source pools".
import { describe, expect, it } from 'vitest';
import { runSheetRule, sheetActor, sheetSources } from '../automation-v2/dispatch';
import { automationMigrationProblems, syncAutomationState, type SourceState } from './automation-state';
import { emptyCharacter, normalizeSheet, type CharacterSheet, type DomainCard, type Feature } from './data';
import type { Automation } from './engine';

const auto = (value: unknown) => value as Automation;
const feature = (name: string, automation: unknown): Feature => ({ source: 'Class', name, text: '', automation: auto(automation) });
const card = (name: string, extra: Partial<DomainCard> = {}): DomainCard =>
  ({ level: 1, domain: 'Grace', type: 'Ability', name, text: '', recall: 0, ...extra });
const passive = (...steps: unknown[]) => ({ id: 'pools', trigger: { type: 'passive' }, steps });
const shares = (id: string, pool: string, initial = 0) => ({ rules: [passive({ type: 'resource', id, label: id, initial, pool })] });
const binds = (id: string, pool: string) => ({ rules: [passive({ type: 'bindPool', id, pool, access: 'write' }),
  { id: 'spend', label: 'Spend', trigger: { type: 'action' }, steps: [{ type: 'spend', resource: { resource: id }, amount: 1 }] }] });

function sheet(): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.features = [
    feature('Favor', shares('favor', 'favor', 3)),
    feature('Toxic Concoctions', shares('tokens', 'poison')),
    feature('Dark Aegis', binds('favor', 'favor')),
    feature('Venomancer', binds('poison', 'poison')),
  ];
  c.resources = { favor: 2, poison: 4 };
  return c;
}

const record = (c: CharacterSheet, name: string): SourceState | undefined =>
  Object.values(c.automationState?.sources ?? {}).find(item => item.source.name === name);
const key = (c: CharacterSheet, name: string) => c.features.find(row => row.name === name)!.instanceId!;

describe('shared pool migration from legacy resources', () => {
  it('seeds the sharing source from the legacy pool key, keeps the legacy field, and gives binders no slot', () => {
    const c = sheet();
    expect(syncAutomationState(c)).toBeUndefined();
    expect(record(c, 'Favor')).toEqual({ source: { kind: 'feature', name: 'Favor' }, resources: { favor: 2 } });
    // The local ID differs from the pool ID: the legacy value is keyed by the pool, as v1 shared it by that ID.
    expect(record(c, 'Toxic Concoctions')).toEqual({ source: { kind: 'feature', name: 'Toxic Concoctions' }, resources: { tokens: 4 } });
    expect(record(c, 'Dark Aegis')).toBeUndefined();
    expect(record(c, 'Venomancer')).toBeUndefined();
    expect(c.resources).toEqual({ favor: 2, poison: 4 });
    expect(automationMigrationProblems(c)).toEqual([]);
  });

  it('round-trips through save and load, and never overwrites a migrated value from the legacy field', async () => {
    const first = normalizeSheet(JSON.parse(JSON.stringify(sheet())), 'Hero');
    const json = JSON.stringify(first);
    const second = normalizeSheet(JSON.parse(json), 'Hero');
    expect(JSON.stringify(second)).toBe(json);
    expect(record(second, 'Favor')!.resources).toEqual({ favor: 2 });

    // A binder spends the pool: the change lands in the sharing source's record only.
    const result = await runSheetRule(second, key(second, 'Dark Aegis'), 'spend');
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(result.state.sources[key(second, 'Favor')].resources).toEqual({ favor: 1 });
    second.automationState = { version: 1, sources: result.state.sources };
    second.resources = { favor: 9, poison: 4 };
    const third = normalizeSheet(JSON.parse(JSON.stringify(second)), 'Hero');
    expect(record(third, 'Favor')!.resources).toEqual({ favor: 1 });
    expect(third.resources).toEqual({ favor: 9, poison: 4 });
  });

  it('migrates a borrowed card\'s pool from its prefixed legacy key into its own namespace', async () => {
    const c = emptyCharacter('Hero');
    c.mancer = { done: true };
    c.loadout = [card('Copycat', { borrowedCard: { sourceActorId: 'ally', sourceActorName: 'Ally', card: card('Dark Army', {
      automation: auto({ rules: [passive({ type: 'resource', id: 'fiends', label: 'Fiends', initial: 0, pool: 'fiends' })] }),
    }) } } as Partial<DomainCard>)];
    c.features = [feature('Commander', binds('fiends', 'fiends'))];
    c.resources = { 'Copycat/Dark Army/fiends': 3, fiends: 7 };
    expect(syncAutomationState(c)).toBeUndefined();
    expect(record(c, 'Dark Army')!.resources).toEqual({ fiends: 3 });
    // The character's own binding cannot reach the borrowed copy's pool, as v1 kept it under the Copycat prefix.
    const result = await runSheetRule(c, key(c, 'Commander'), 'spend');
    expect(result).toMatchObject({ status: 'failed', diagnostics: [{ message: 'Resource unavailable: no active v2 source shares the pool "fiends"' }] });
  });

  it('reports a legacy pool value that cannot migrate, keeps it, and does not run the source on its initial value', () => {
    const c = sheet();
    c.resources = { favor: 'lots' as unknown as number, poison: 4 };
    expect(syncAutomationState(c)).toBeUndefined();
    expect(record(c, 'Favor')).toBeUndefined();
    expect(c.resources.favor).toBe('lots');
    const message = 'The saved value of "favor" ("lots") is not a number, so its resource "favor" cannot take it over. '
      + 'The saved value is kept unchanged; repair or remove it in the saved character, then reload the sheet.';
    expect(automationMigrationProblems(c)).toEqual([{ source: key(c, 'Favor'), name: 'Favor', message }]);
    const { sources, problems } = sheetSources(c);
    expect(problems).toEqual([{ source: key(c, 'Favor'), name: 'Favor', message }]);
    expect(sources.map(source => source.name)).toEqual(['Toxic Concoctions', 'Dark Aegis', 'Venomancer']);

    // Repairing the saved value migrates it on the next sync.
    c.resources.favor = 1;
    expect(syncAutomationState(c)).toBeUndefined();
    expect(record(c, 'Favor')!.resources).toEqual({ favor: 1 });
    expect(sheetSources(c).problems).toEqual([]);
  });

  it('ignores an invalid legacy value once the source holds its own value', () => {
    const c = sheet();
    expect(syncAutomationState(c)).toBeUndefined();
    c.resources = { favor: null as unknown as number, poison: 4 };
    expect(syncAutomationState(c)).toBeUndefined();
    expect(automationMigrationProblems(c)).toEqual([]);
    expect(record(c, 'Favor')!.resources).toEqual({ favor: 2 });
  });

  it('reports both sources and runs neither when two sources share one pool', () => {
    const c = sheet();
    c.features.push(feature('Second Patron', shares('tokens', 'favor', 1)));
    expect(syncAutomationState(c)).toBeUndefined();
    const { sources, problems } = sheetSources(c);
    expect(problems).toEqual([
      { source: key(c, 'Favor'), name: 'Favor', message: 'Shares the pool "favor", which "Second Patron" also shares; only one active source may share a pool, so none of them can run' },
      { source: key(c, 'Second Patron'), name: 'Second Patron', message: 'Shares the pool "favor", which "Favor" also shares; only one active source may share a pool, so none of them can run' },
    ]);
    expect(sources.map(source => source.name)).toEqual(['Toxic Concoctions', 'Dark Aegis', 'Venomancer']);
  });
});

describe('scars and permanently marked HP stay first-class core tracks', () => {
  it('are read from the sheet fields with no generic slot and survive a round trip unchanged', () => {
    const c = emptyCharacter('Hero');
    c.mancer = { done: true };
    c.hope = { slots: 4, total: 6, on: 2 };
    c.scars = 2;
    c.hp = { slots: 6, total: 12, on: 3 };
    c.permanentHp = 1;
    const loaded = normalizeSheet(JSON.parse(JSON.stringify(c)), 'Hero');
    expect(loaded).toMatchObject({ scars: 2, permanentHp: 1 });
    expect(loaded.automationState).toBeUndefined();
    expect(sheetActor(loaded, 'self').tracks).toMatchObject({ scars: { marked: 2, max: 6 }, permanentHp: { marked: 1, max: 6 },
      hope: { current: 2, max: 4 } });
    const fresh = emptyCharacter('Fresh');
    expect(sheetActor(fresh, 'self').tracks).toMatchObject({ scars: { marked: 0 }, permanentHp: { marked: 0 } });
  });
});
