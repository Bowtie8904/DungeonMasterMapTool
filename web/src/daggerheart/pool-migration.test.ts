// Task N1: shared pools on a sheet. Their values live in the sheet's character-level `resources` map, which v1 reads and
// writes too, so saved v1 values keep their meaning with no copy, v2 changes reach v1 readers, and several sharing
// sources share one value. Also visible failures for unusable saved values, Copycat namespaces, and the ownerless core
// tracks (scars, permanentHp) that stay first-class sheet fields. Contract: docs/AUTOMATION_V2_SCHEMA.md,
// "Shared and cross-source pools".
import { describe, expect, it } from 'vitest';
import { runSheetRule, sheetActor, sheetSources } from '../automation-v2/dispatch';
import type { RuntimeResult } from '../automation-v2/runtime';
import { automationMigrationProblems, syncAutomationState } from './automation-state';
import { emptyCharacter, normalizeSheet, type CharacterSheet, type DomainCard, type Feature, type InventoryItem } from './data';
import { evalValue, syncResources } from './engine';
import type { Automation } from '../automation-v2/v1-types';
import { withTexts } from '../automation-v2/test-texts';

const auto = (value: unknown) => value as Automation;
// Task TX2b: the rules carry the texts the sheet showed for them.
const feature = (name: string, automation: unknown): Feature => ({ source: 'Class', name, text: '', automation: auto(withTexts(automation, name, 'Class')) });
const card = (name: string, extra: Partial<DomainCard> = {}): DomainCard =>
  ({ level: 1, domain: 'Grace', type: 'Ability', name, text: '', recall: 0, ...extra });
const item = (name: string, qty: number, automation: unknown): InventoryItem =>
  ({ name, note: '', type: 'gear', qty, automation: auto(withTexts(automation, name)) } as InventoryItem);
const passive = (...steps: unknown[]) => ({ id: 'pools', trigger: { type: 'passive' }, steps });
const shares = (id: string, pool: string, initial = 0) => ({ rules: [passive({ type: 'resource', id, label: id, initial, pool })] });
const binds = (id: string, pool: string) => ({ rules: [passive({ type: 'bindPool', id, pool, access: 'write' }),
  { id: 'spend', label: 'Spend', trigger: { type: 'action' }, steps: [{ type: 'spend', resource: { resource: id }, amount: 1 },
    { type: 'let', value: { expr: `resources.${id}` }, as: 'left' }] },
  { id: 'read', label: 'Read', trigger: { type: 'action' }, steps: [{ type: 'let', value: { expr: `resources.${id}` }, as: 'held' }] }] });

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

const key = (c: CharacterSheet, name: string) => [...c.features, ...c.inventory, ...c.loadout, ...c.vault]
  .find(row => row.name === name)!.instanceId!;

function completed(result: RuntimeResult) {
  if (result.status !== 'completed') throw new Error(`Expected completion, got ${JSON.stringify(result)}`);
  return result;
}

describe('shared pools live in the sheet\'s resources map', () => {
  it('keep saved v1 values in place: no source record, no copy', async () => {
    const c = sheet();
    expect(syncAutomationState(c)).toBeUndefined();
    expect(c.automationState).toBeUndefined();
    expect(c.resources).toEqual({ favor: 2, poison: 4 });
    // The local ID differs from the pool ID: the value is the pool's, as v1 shared it by that ID.
    expect(completed(await runSheetRule(c, key(c, 'Venomancer'), 'spend')).results.left).toBe(3);
    expect(automationMigrationProblems(c)).toEqual([]);
  });

  it('a v2 spend reaches v1 readers and round-trips through save and load', async () => {
    const c = normalizeSheet(JSON.parse(JSON.stringify(sheet())), 'Hero');
    const result = completed(await runSheetRule(c, key(c, 'Dark Aegis'), 'spend'));
    expect(result.state.pools).toEqual({ favor: 1, poison: 4 });
    // The host batch writes the staged pool values into the sheet's resources map.
    c.resources = { ...c.resources, ...result.state.pools };
    expect(evalValue('@favor', c)).toBe(1);
    const json = JSON.stringify(c);
    const reloaded = normalizeSheet(JSON.parse(json), 'Hero');
    expect(JSON.stringify(reloaded)).toBe(json);
    expect(reloaded.resources).toEqual({ favor: 1, poison: 4 });
  });

  it('stores a v2 pool\'s initial value where v1 reads it, also for a saved null', () => {
    const c = sheet();
    c.resources = { poison: null as unknown as number };
    syncAutomationState(c);
    syncResources(c);
    expect(c.resources).toEqual({ favor: 3, poison: 0 });
    expect(evalValue('@favor', c)).toBe(3);
    expect(automationMigrationProblems(c)).toEqual([]);
  });

  it('a pool only an owned card\'s spell shares is not defined, as v1 reads no resources from such spells', async () => {
    const c = emptyCharacter('Hero');
    c.mancer = { done: true };
    c.loadout = [card('Grimoire', { type: 'Grimoire', spells: [{ name: 'Glyph', text: '', automation: auto(shares('glyphs', 'glyphs', 2)) }] } as Partial<DomainCard>)];
    c.features = [feature('Scribe', binds('glyphs', 'glyphs'))];
    expect(syncAutomationState(c)).toBeUndefined();
    syncResources(c);
    expect(c.resources).toEqual({});
    expect(await runSheetRule(c, key(c, 'Scribe'), 'read')).toMatchObject({ status: 'failed',
      diagnostics: [{ message: 'Resource unavailable: no active v2 source shares the pool "glyphs"' }] });
  });

  it('the last sharing source in v1\'s resource order defines the pool: a feature after armor', async () => {
    const c = emptyCharacter('Hero');
    c.mancer = { done: true };
    c.activeArmor = { name: 'Warded Mail', score: 4, major: 7, severe: 15, tier: 1,
      automation: auto({ rules: [passive({ type: 'resource', id: 'ward', label: 'Ward', initial: 5, max: 9, pool: 'ward' })] }) };
    c.features = [feature('Warden', { rules: [passive({ type: 'resource', id: 'ward', label: 'Ward', initial: 1, max: 2, pool: 'ward' })] }),
      feature('Reader', binds('ward', 'ward'))];
    expect(syncAutomationState(c)).toBeUndefined();
    // Sheet instance order lists features before armor; v1 reads armor first, so the feature's definition wins.
    expect(completed(await runSheetRule(c, key(c, 'Reader'), 'read')).results.held).toBe(1);
    syncResources(c);
    expect(c.resources).toEqual({ ward: 1 });
  });

  it('two features sharing one pool and two copies of the same item share one value', async () => {
    const c = sheet();
    c.features.push(feature('Second Patron', shares('tokens', 'favor', 1)));
    c.inventory = [item('Charm', 1, shares('charge', 'charge', 2)), item('Charm', 1, shares('charge', 'charge', 2)),
      item('Wand', 1, binds('charge', 'charge'))];
    expect(syncAutomationState(c)).toBeUndefined();
    expect(sheetSources(c).problems).toEqual([]);
    expect(completed(await runSheetRule(c, key(c, 'Dark Aegis'), 'spend')).state.pools).toMatchObject({ favor: 1 });
    expect(completed(await runSheetRule(c, key(c, 'Wand'), 'spend')).state.pools).toMatchObject({ charge: 1 });
  });

  it('keeps the value while the sharing source is unequipped; the binder reads it but cannot change it', async () => {
    const c = emptyCharacter('Hero');
    c.mancer = { done: true };
    c.vault = [card('Favor Card', { automation: auto(shares('favor', 'favor', 3)) })];
    c.features = [feature('Dark Aegis', binds('favor', 'favor'))];
    c.resources = { favor: 2 };
    expect(syncAutomationState(c)).toBeUndefined();
    syncResources(c);
    expect(c.resources).toEqual({ favor: 2 });
    expect(completed(await runSheetRule(c, key(c, 'Dark Aegis'), 'read')).results.held).toBe(2);
    expect(await runSheetRule(c, key(c, 'Dark Aegis'), 'spend')).toMatchObject({ status: 'failed',
      diagnostics: [{ code: 'reference', message: 'Resource unavailable: no active v2 source shares the pool "favor"' }] });
    // Equipping it again makes the kept value usable.
    c.loadout = c.vault;
    c.vault = [];
    expect(completed(await runSheetRule(c, key(c, 'Dark Aegis'), 'spend')).state.pools).toEqual({ favor: 1 });
  });

  it('a borrowed card spends the character\'s pool, and keeps its own pools under its Copycat prefix', async () => {
    const c = emptyCharacter('Hero');
    c.mancer = { done: true };
    c.features = [feature('Favor', shares('favor', 'favor', 3)), feature('Commander', binds('fiends', 'fiends'))];
    c.loadout = [card('Copycat', { borrowedCard: { sourceActorId: 'ally', sourceActorName: 'Ally', card: card('Dark Army', {
      automation: auto(withTexts({ rules: [...binds('favor', 'favor').rules,
        passive({ type: 'resource', id: 'fiends', label: 'Fiends', initial: 0, pool: 'fiends' })].map((rule, i) => ({ ...rule, id: `r${i}` })) }, 'Dark Army')),
    }) } } as Partial<DomainCard>)];
    c.resources = { favor: 2, 'Copycat/Dark Army/fiends': 3 };
    expect(syncAutomationState(c)).toBeUndefined();
    const borrowed = `${key(c, 'Copycat')}/borrowed`;
    expect(completed(await runSheetRule(c, borrowed, 'r1')).state.pools).toMatchObject({ favor: 1, 'Copycat/Dark Army/fiends': 3 });
    // The character's own binding cannot reach the borrowed copy's pool.
    expect(await runSheetRule(c, key(c, 'Commander'), 'spend')).toMatchObject({ status: 'failed',
      diagnostics: [{ message: 'Resource unavailable: no active v2 source shares the pool "fiends"' }] });
  });

  it('reports a saved value that is not a number, keeps it, and does not run its sharing source', () => {
    const c = sheet();
    c.resources = { favor: 'lots' as unknown as number, poison: 4 };
    expect(syncAutomationState(c)).toBeUndefined();
    syncResources(c);
    expect(c.resources.favor).toBe('lots');
    const message = 'The saved value of "favor" ("lots") is not a number, so its resource "favor" cannot use it. '
      + 'The saved value is kept unchanged; repair or remove it in the saved character, then reload the sheet.';
    expect(automationMigrationProblems(c)).toEqual([{ source: key(c, 'Favor'), name: 'Favor', message }]);
    const { sources, problems } = sheetSources(c);
    expect(problems).toEqual([{ source: key(c, 'Favor'), name: 'Favor', message }]);
    expect(sources.map(source => source.name)).toEqual(['Toxic Concoctions', 'Dark Aegis', 'Venomancer']);
    c.resources.favor = 1;
    expect(sheetSources(c).problems).toEqual([]);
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
    expect(sheetActor(emptyCharacter('Fresh'), 'self').tracks).toMatchObject({ scars: { marked: 0 }, permanentHp: { marked: 0 } });
    const noTotal = emptyCharacter('No Total');
    delete (noTotal.hope as { total?: number }).total;
    expect(sheetActor(noTotal, 'self').tracks.scars).toEqual({ marked: 0, max: 6 });
    const odd = emptyCharacter('Odd');
    odd.scars = 'two' as unknown as number;
    expect(sheetActor(odd, 'self').tracks.scars).toBeUndefined();
  });
});
