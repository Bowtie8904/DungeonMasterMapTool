import { afterEach, describe, expect, it, vi } from 'vitest';
import { getSheet, saveSheet } from '../api';
import { v1CatalogText } from '../catalog-fixtures';
import {
  AUTOMATION_STATE_VERSION, AutomationStateError, MAX_STATE_ITEMS, MAX_STATE_SOURCES, assignInstanceIds, automationStateProblem, carryInstanceIds,
  readAutomationState, sourceInstances, syncAutomationState, validateAutomationState, type AutomationState, type SourceState,
} from './automation-state';
import { emptyCharacter, normalizeSheet, type CharacterSheet, type DomainCard, type Feature, type InventoryItem, type Weapon } from './data';
import { availableRollTriggers, runAction, type ActiveEffect, type Automation } from './engine';
import { autosave, loadCharacter } from './persist';
import { syncGeneratedWeapon as syncBrawler } from './generated-weapon';
import type { CompendiumEntry } from './compendium';
import { replaceAncestry, setTransformation, type RulesData } from './rules';
import { convertV1Automation } from '../automation-v2/convert-v1';

vi.mock('../api', async () => {
  const actual = await vi.importActual<typeof import('../api')>('../api');
  return { ...actual, getSheet: vi.fn(), saveSheet: vi.fn() };
});

afterEach(() => { vi.unstubAllGlobals(); vi.clearAllMocks(); });

const auto = (value: unknown) => value as Automation;
const feature = (name: string, automation?: unknown): Feature => ({ source: 'Class', name, text: '', automation: auto(automation) });
const card = (name: string, extra: Partial<DomainCard> = {}): DomainCard =>
  ({ level: 1, domain: 'Grace', type: 'Ability', name, text: '', recall: 0, ...extra });
const weapon = (name: string, automation?: unknown): Weapon =>
  ({ name, trait: 'Agility', range: 'Melee', damage: 'd8', damageType: 'phys', automation: auto(automation) } as unknown as Weapon);
const effect = (value: Partial<ActiveEffect> & { id: string; name: string }): ActiveEffect => ({ kind: 'buff', ...value } as ActiveEffect);
const blank = (): CharacterSheet => { const c = emptyCharacter('Hero'); c.mancer = { done: true }; return c; };
const sources = (c: CharacterSheet): Record<string, SourceState> => c.automationState?.sources ?? {};
const byName = (c: CharacterSheet, name: string): [string, SourceState] =>
  Object.entries(sources(c)).find(([, record]) => record.source.name === name)!;
const id = (rows: Array<{ name: string; instanceId?: string }>, name: string, nth = 0) =>
  rows.filter(row => row.name === name)[nth].instanceId!;

/** A saved sheet in the pre-task-B shape with every legacy feature-state field the mirror maps. */
function legacySheet(): CharacterSheet {
  const c = blank();
  c.features = [
    feature('Battle Stance', { stances: [{ name: 'Reliable', tier: 1, effect: { name: 'Reliable', kind: 'buff' } }] }),
    feature('Brawler', { unarmedWeapon: { name: 'Fists', range: 'Melee', damage: 'd8', damageType: 'phys' } }),
    feature('Elementalist', { elementChoice: ['Fire', 'Water'] }),
    feature('Rally', { resources: [{ id: 'rally', label: 'Rally' }], actions: [{ id: 'roll', label: 'Roll' }] }),
    feature('Prayer Dice', { dicePool: { id: 'prayer', label: 'Prayer Dice', count: 2, sides: 4 } }),
    feature('Companion', { companion: { options: [{ id: 'aware', name: 'Aware', automation: { resources: [{ id: 'aware', label: 'Aware' }] } }] } }),
  ];
  c.heritage = [feature('Thick Skin', { actions: [{ id: 'reduce', label: 'Reduce' }] })];
  c.loadout = [
    card('Vitality', { automation: auto({ actions: [{ id: 'vitality', label: 'Vitality', specialAction: 'vitality' }] }) }),
    card('Banish', { banishDifficulty: 14 }),
    card('Grimoire', { type: 'Grimoire', spells: [{ name: 'Spark', text: '' }, { name: 'Ward', text: '' }] }),
    card('Copycat', { borrowedCard: { sourceActorId: 'ally', sourceActorName: 'Ally', card: card('Book of Ava', {
      banishDifficulty: 12,
      automation: auto({ dicePool: { id: 'Copycat/Book of Ava/prayer', label: 'Prayer', count: 1, sides: 4 },
        resources: [{ id: 'Copycat/Book of Ava/rally', label: 'Rally' }] }),
      spells: [{ name: 'Glyph', text: '' }],
    }) } }),
  ];
  c.vault = [card('Rally', { automation: auto({ actions: [{ id: 'cheer', label: 'Cheer' }] }) })];
  c.activeWeapons = [weapon('Dagger', { actions: [{ id: 'stab', label: 'Stab' }] })];
  c.carriedWeapons = [weapon('Dagger', { actions: [{ id: 'stab', label: 'Stab' }] })];
  c.activeArmor = { name: 'Plate', score: 4, tier: 1, automation: auto({ mitigations: [{ id: 'block' }] }) } as CharacterSheet['activeArmor'];
  c.inventory = [{ name: 'Potion', type: 'consumable', qty: 2 } as InventoryItem];
  c.knownStances = ['Reliable', 'Fortified'];
  c.brawlerTrait = 'Strength';
  c.element = 'Fire';
  c.vitalityBenefits = ['hp', 'stress'];
  c.vitalityEffectRemoved = true;
  c.resources = { rally: 3, 'Copycat/Book of Ava/rally': 1, aware: 2, glow: 5 };
  c.usage = {
    'feat:Rally': { used: 1, per: 'session' },
    'feat:Rally:action:roll': { used: 2, per: 'shortRest' },
    'feat:Thick Skin:action:reduce': { used: 1, per: 'longRest' },
    'card:Rally:roll:cheer': { used: 1, per: 'rest' },
    'card:Grimoire/Spark': { used: 1, per: 'rest' },
    'card:Copycat/Book of Ava': { used: 1, per: 'longRest' },
    'card:Copycat/Book of Ava/Glyph': { used: 1, per: 'scene' },
    'weapon:Dagger:action:stab': { used: 1, per: 'scene' },
    'armor:Plate:mitigation:block': { used: 1, per: 'rest' },
    'item:Potion': { used: 1, per: 'session' },
    'feat:Aware': { used: 1, per: 'longRest' },
    'feat:Glowing': { used: 1, per: 'scene' },
    'effect:lunar:0': { used: 1, per: 'session' },
    'feat:Unknown': { used: 9, per: 'rest' },
  };
  c.companion = { name: 'Rook', animal: 'Wolf', attack: 'Bite', damageType: 'phys', experiences: [], experienceStats: [],
    training: [{ id: 'aware' }, { id: 'aware' }, { id: 'missing' }], stress: { slots: 3, total: 6, on: 0 }, evasion: 10,
    damage: 'd6', range: 'Melee' } as unknown as CharacterSheet['companion'];
  c.effects = [
    effect({ id: 'stance-1', name: 'Reliable', stance: true }),
    effect({ id: 'p1', name: 'Prayer die', dicePool: 'prayer', counter: { value: 3, max: 4 } }),
    effect({ id: 'p2', name: 'Prayer die', dicePool: 'prayer', counter: { value: 1, max: 4 } }),
    effect({ id: 'b1', name: 'Borrowed prayer die', dicePool: 'Copycat/Book of Ava/prayer', counter: { value: 2, max: 4 } }),
    effect({ id: 'lunar', name: 'Waxing', counter: { value: 4, max: 6 } }),
    effect({ id: 'glow', name: 'Glow', resources: [{ id: 'glow', label: 'Glow' }] as ActiveEffect['resources'],
      features: [feature('Glowing')] }),
  ];
  return c;
}

describe('persisted automation state shape and round trip', () => {
  it('migrates a legacy sheet once, validates, and round-trips identically without mutating stored input', () => {
    const stored = JSON.parse(JSON.stringify(legacySheet())) as CharacterSheet;
    const before = JSON.stringify(stored);
    const first = normalizeSheet(stored, 'Hero');
    expect(JSON.stringify(stored)).toBe(before);
    expect(first.automationState?.version).toBe(AUTOMATION_STATE_VERSION);
    expect(validateAutomationState(first.automationState)).toBe(first.automationState);
    expect(automationStateProblem(first)).toBeUndefined();
    expect(readAutomationState(first)).toBe(first.automationState);

    const json = JSON.stringify(first);
    const second = normalizeSheet(JSON.parse(json), 'Hero');
    expect(JSON.stringify(second)).toBe(json);
    syncAutomationState(second);
    expect(JSON.stringify(second)).toBe(json);
  });

  it('keeps core tracks first-class and out of generic state', () => {
    const c = legacySheet();
    c.hp.on = 3; c.stress.on = 2; c.hope.on = 4; c.armorTrack.on = 1;
    syncAutomationState(c);
    expect([c.hp.on, c.stress.on, c.hope.on, c.armorTrack.on]).toEqual([3, 2, 4, 1]);
    const keys = Object.values(sources(c)).flatMap(record =>
      [record.resources, record.counters, record.state, record.modes].flatMap(section => Object.keys(section ?? {})));
    for (const track of ['hp', 'stress', 'hope', 'armor', 'armorTrack']) expect(keys).not.toContain(track);
  });

  it('omits generic state when no source has state, and emits records with a stable key order', () => {
    const c = blank();
    c.features = [feature('Plain')];
    syncAutomationState(c);
    expect(c.automationState).toBeUndefined();
    expect('automationState' in c).toBe(false);

    const migrated = legacySheet();
    syncAutomationState(migrated);
    for (const record of Object.values(sources(migrated))) {
      const order = ['source', 'legacy', 'resources', 'counters', 'state', 'entities', 'modes'].filter(key => key in record);
      expect(Object.keys(record)).toEqual(order);
      for (const section of ['resources', 'counters', 'state', 'modes'] as const)
        if (record[section]) expect(Object.keys(record[section]!)).toEqual(Object.keys(record[section]!).sort());
    }
  });
});

describe('source instance identity', () => {
  it('assigns deterministic, sequential per-sheet IDs to top-level rows and leaves nested snapshots untouched', () => {
    const a = legacySheet();
    const b = legacySheet();
    assignInstanceIds(a);
    assignInstanceIds(b);
    const rows = [...a.features, ...a.heritage, ...a.loadout, ...a.vault, ...a.activeWeapons, ...a.carriedWeapons,
      a.activeArmor!, ...a.carriedArmor, ...a.inventory];
    expect(rows.every(row => /^(feat|heritage|card|weapon|armor|item)-\d+$/.test(row.instanceId!))).toBe(true);
    expect(rows.map(row => Number(row.instanceId!.split('-')[1]))).toEqual(rows.map((_, i) => i + 1));
    expect(a.nextInstanceId).toBe(rows.length + 1);
    expect(a.features[0].instanceId).toMatch(/^feat-/);
    expect(a.heritage[0].instanceId).toMatch(/^heritage-/);
    expect(a.loadout[0].instanceId).toMatch(/^card-/);
    expect(a.activeArmor!.instanceId).toMatch(/^armor-/);
    expect(a.inventory[0].instanceId).toMatch(/^item-/);
    expect(b.features.map(f => f.instanceId)).toEqual(a.features.map(f => f.instanceId));
    expect(a.carriedWeapons[0].instanceId).not.toBe(a.activeWeapons[0].instanceId);
    expect(a.loadout[3].borrowedCard!.card.instanceId).toBeUndefined();
    expect('instanceId' in a.loadout[2].spells![0]).toBe(false);
    expect('instanceId' in a.effects[0]).toBe(false);
  });

  it('never reuses an ID: a reacquired same-name row does not inherit the removed row state', () => {
    const rules = { rules: [{ id: 'limits', trigger: { type: 'passive' }, steps: [{ type: 'counter', id: 'source', max: 1, per: 'longRest' }] }] };
    const c = blank();
    c.inventory = [{ name: 'Charm', type: 'gear', qty: 1, automation: auto(rules) }];
    syncAutomationState(c);
    const first = c.inventory[0].instanceId!;
    c.automationState = { version: 1, sources: { [first]: { source: { kind: 'item', name: 'Charm' }, counters: { source: { used: 1, per: 'longRest' } } } } };
    const stored = JSON.parse(JSON.stringify(c)) as CharacterSheet;

    const reloaded = normalizeSheet(JSON.parse(JSON.stringify(stored)), 'Hero');
    expect(reloaded.inventory[0].instanceId).toBe(first);
    expect(JSON.stringify(normalizeSheet(JSON.parse(JSON.stringify(reloaded)), 'Hero'))).toBe(JSON.stringify(reloaded));

    reloaded.inventory = [];
    syncAutomationState(reloaded);
    reloaded.inventory.push({ name: 'Charm', type: 'gear', qty: 1, automation: auto(rules) });
    const saved = JSON.parse(JSON.stringify(reloaded)) as CharacterSheet;
    const again = normalizeSheet(saved, 'Hero');
    const second = again.inventory[0].instanceId!;
    expect(second).not.toBe(first);
    expect(sources(again)[first].counters!.source.used).toBe(1);
    expect(sources(again)[second]).toBeUndefined();
    expect(normalizeSheet(JSON.parse(JSON.stringify(again)), 'Hero').inventory[0].instanceId).toBe(second);
  });

  it('allocates above saved state keys and the stored counter even when no row still holds the old ID', () => {
    const c = blank();
    c.nextInstanceId = 4;
    c.automationState = { version: 1, sources: { 'item-9': { source: { kind: 'item', name: 'Gone' }, state: { kept: true } } } };
    c.features = [feature('Fresh')];
    assignInstanceIds(c);
    expect(c.features[0].instanceId).toBe('feat-10');
    expect(c.nextInstanceId).toBe(11);

    const bad = blank();
    bad.automationState = { version: 7, sources: { 'feat-20/spell:Spark': {} } } as unknown as AutomationState;
    bad.nextInstanceId = 3;
    bad.features = [feature('Fresh')];
    assignInstanceIds(bad);
    expect(bad.features[0].instanceId).toBe('feat-21');
  });

  it('keeps generated and rebuilt rows on their existing IDs', () => {
    const c = blank();
    c.features = [feature('Brawler', { unarmedWeapon: { name: 'Fists', range: 'Melee', damage: 'd8', damageType: 'phys' } })];
    syncBrawler(c);
    syncAutomationState(c);
    const fists = c.activeWeapons[0].instanceId!;
    const next = c.nextInstanceId;
    for (let i = 0; i < 3; i++) { syncBrawler(c); syncAutomationState(c); }
    expect(c.activeWeapons[0].instanceId).toBe(fists);
    expect(c.nextInstanceId).toBe(next);

    const previous = [{ name: 'A', instanceId: 'heritage-1' }, { name: 'B', instanceId: 'heritage-2' }];
    const rebuilt: Array<{ name: string; instanceId?: string }> = [{ name: 'B' }, { name: 'C' }, { name: 'A', instanceId: 'heritage-7' }];
    carryInstanceIds(previous, rebuilt);
    expect(rebuilt.map(row => row.instanceId)).toEqual(['heritage-2', undefined, 'heritage-7']);
  });

  it('keeps retained ancestry and transformation features on their IDs and gives reacquired ones new IDs', () => {
    const ancestries = [{ name: 'Elf', features: [{ name: 'Quick Reactions', text: '' }, { name: 'Celestial Trance', text: '' }] }] as
      unknown as CompendiumEntry[];
    const c = blank();
    replaceAncestry(ancestries, c, 'Elf');
    syncAutomationState(c);
    const [quick, trance] = [id(c.heritage, 'Quick Reactions'), id(c.heritage, 'Celestial Trance')];
    replaceAncestry(ancestries, c, 'Elf', 'Celestial Trance');
    syncAutomationState(c);
    expect(c.heritage.map(f => [f.name, f.instanceId])).toEqual([['Celestial Trance', trance]]);
    replaceAncestry(ancestries, c, 'Elf');
    syncAutomationState(c);
    expect(id(c.heritage, 'Celestial Trance')).toBe(trance);
    expect(id(c.heritage, 'Quick Reactions')).not.toBe(quick);

    const d = { ancestries, transformations: [{ name: 'Vampire', features: [{ name: 'Bite', text: '' }] }] } as unknown as RulesData;
    setTransformation(d, c, 'Vampire');
    syncAutomationState(c);
    const bite = id(c.heritage, 'Bite');
    setTransformation(d, c, 'Vampire');
    syncAutomationState(c);
    expect(id(c.heritage, 'Bite')).toBe(bite);
    setTransformation(d, c, '');
    setTransformation(d, c, 'Vampire');
    syncAutomationState(c);
    expect(id(c.heritage, 'Bite')).not.toBe(bite);
  });

  it('keeps the first valid ID and replaces invalid, reserved and duplicate IDs', () => {
    const c = blank();
    c.features = [{ ...feature('A'), instanceId: 'kept' }, { ...feature('B'), instanceId: 'kept' },
      { ...feature('C'), instanceId: 'bad id!' }, { ...feature('D'), instanceId: '__proto__' }];
    c.inventory = [{ name: 'A', type: 'gear', qty: 1, instanceId: 'kept' }];
    assignInstanceIds(c);
    expect(c.features[0].instanceId).toBe('kept');
    expect(c.features.slice(1).map(f => f.instanceId)).toEqual(Array(3).fill(expect.stringMatching(/^feat-/)));
    expect(c.inventory[0].instanceId).toMatch(/^item-/);
    expect(new Set([...c.features, ...c.inventory].map(row => row.instanceId)).size).toBe(5);
  });

  it('copies only changed rows when rows are shared with stored input', () => {
    const stored = legacySheet();
    stored.features[0].instanceId = 'feat-existing';
    const sheet = { ...stored, features: stored.features, activeArmor: stored.activeArmor } as CharacterSheet;
    assignInstanceIds(sheet, true);
    expect(stored.features[1].instanceId).toBeUndefined();
    expect(stored.activeArmor!.instanceId).toBeUndefined();
    expect(sheet.features).not.toBe(stored.features);
    expect(sheet.features[0]).toBe(stored.features[0]);
    expect(sheet.features[1]).not.toBe(stored.features[1]);
    expect(sheet.features[1].instanceId).toMatch(/^feat-/);
    expect(sheet.activeArmor!.instanceId).toMatch(/^armor-/);
  });

  it('enumerates nested, borrowed, training and effect instances with distinct keys', () => {
    const c = legacySheet();
    assignInstanceIds(c);
    const keys = sourceInstances(c).map(instance => [instance.key, instance.kind, instance.legacyKey]);
    const grimoire = id(c.loadout, 'Grimoire');
    const copycat = id(c.loadout, 'Copycat');
    const owner = id(c.features, 'Companion');
    expect(keys).toEqual(expect.arrayContaining([
      [`${grimoire}/spell:Spark`, 'spell', 'card:Grimoire/Spark'],
      [`${grimoire}/spell:Ward`, 'spell', 'card:Grimoire/Ward'],
      [`${copycat}/borrowed`, 'borrowed', 'card:Copycat/Book of Ava'],
      [`${copycat}/borrowed/spell:Glyph`, 'spell', 'card:Copycat/Book of Ava/Glyph'],
      [`${owner}/training:aware`, 'training', 'feat:Aware'],
      ['effect:glow', 'effect', 'effect:glow'],
      ['effect:glow/feature:0', 'effectFeature', 'feat:Glowing'],
    ]));
    expect(keys.filter(([key]) => String(key).includes('training:'))).toHaveLength(1);
    expect(new Set(keys.map(([key]) => key)).size).toBe(keys.length);
  });
});

describe('legacy feature-state migration', () => {
  const migrated = () => { const c = legacySheet(); syncAutomationState(c); return c; };

  it('maps usage keys to source counters and generated action, option and mitigation counters', () => {
    const c = migrated();
    expect(byName(c, 'Rally')[1]).toMatchObject({ source: { kind: 'feature', name: 'Rally' }, legacy: true,
      resources: { rally: 3 }, counters: { 'action-roll': { used: 2, per: 'shortRest' }, source: { used: 1, per: 'session' } } });
    expect(byName(c, 'Thick Skin')[1]).toMatchObject({ source: { kind: 'heritage' }, counters: { 'action-reduce': { used: 1, per: 'longRest' } } });
    expect(sources(c)[id(c.vault, 'Rally')].counters).toEqual({ 'option-cheer': { used: 1, per: 'rest' } });
    expect(sources(c)[c.activeArmor!.instanceId!].counters).toEqual({ 'mitigation-block': { used: 1, per: 'rest' } });
    expect(sources(c)[id(c.inventory, 'Potion')].counters).toEqual({ source: { used: 1, per: 'session' } });
    expect(JSON.stringify(c.automationState)).not.toContain('Unknown');
    expect(JSON.stringify(c.automationState)).not.toContain('"used":9');
  });

  it('ignores malformed usage entries and counter IDs that are not local IDs', () => {
    const c = blank();
    c.features = [feature('Rally')];
    c.usage = { 'feat:Rally': { used: -1, per: 'rest' }, 'feat:Rally:action:bad id': { used: 1, per: 'rest' },
      'feat:Rally:roll:ok': { used: 1, per: 'daily' as never }, 'feat:Rally:action:ok': { used: 1.5, per: 'rest' } };
    syncAutomationState(c);
    expect(c.automationState).toBeUndefined();
  });

  it('keeps a spent catalog roll-trigger use attached to its converted v1-to-v2 trigger counter', () => {
    const catalog = JSON.parse(v1CatalogText('items')) as
      { entries: Array<{ name: string; automation?: unknown }> };
    const index = catalog.entries.findIndex(entry => entry.name === 'Red Nose of Hope');
    const legacy = catalog.entries[index].automation as Automation;
    const c = blank();
    c.inventory = [{ name: 'Red Nose of Hope', type: 'gear', qty: 1, automation: structuredClone(legacy) }];
    const trigger = availableRollTriggers(c, { source: 'trait:Presence', hope: 3, fear: 9, total: 12 })
      .find(t => t.source === 'Red Nose of Hope')!;
    expect(runAction(c, trigger.key, trigger.automation, trigger.trigger, trigger.source)).toBeTruthy();
    expect(c.usage).toEqual({ 'item:Red Nose of Hope:action:hope': { used: 1, per: 'longRest' } });
    syncAutomationState(c);
    const key = c.inventory[0].instanceId!;
    expect(sources(c)[key]).toMatchObject({ legacy: true, counters: { 'trigger-hope': { used: 1, per: 'longRest' } } });

    // The item's advantage roll option has no lossless conversion yet; convert its real roll trigger on its own.
    const converted = convertV1Automation({ rollTriggers: legacy.rollTriggers }, 'items', `/entries/${index}/automation`);
    const rules = converted.rules as Array<{ id: string; steps: unknown[] }>;
    expect(rules.find(rule => rule.id === 'limits')!.steps)
      .toContainEqual({ type: 'counter', id: 'trigger-hope', max: 1, per: 'longRest' });
    expect(rules.find(rule => rule.id === 'trigger-hope')!.steps).toContainEqual({ type: 'use', counter: 'trigger-hope' });
    c.inventory[0].automation = converted as unknown as Automation;
    syncAutomationState(c);
    expect(sources(c)[key]).toEqual({ source: { kind: 'item', name: 'Red Nose of Hope' },
      counters: { 'trigger-hope': { used: 1, per: 'longRest' } } });

    c.usage = {};
    const reloaded = normalizeSheet(JSON.parse(JSON.stringify(c)), 'Hero');
    expect(reloaded.inventory[0].instanceId).toBe(key);
    expect(sources(reloaded)[key].counters).toEqual({ 'trigger-hope': { used: 1, per: 'longRest' } });
    expect(sources(reloaded)[key].legacy).toBeUndefined();
  });

  it('maps reserved legacy fields to state and mode slots on the owning source', () => {
    const c = migrated();
    expect(byName(c, 'Battle Stance')[1]).toEqual({ source: { kind: 'feature', name: 'Battle Stance' }, legacy: true,
      state: { knownStances: ['Reliable', 'Fortified'] }, modes: { stance: { mode: 'Reliable', effect: 'stance-1' } } });
    expect(byName(c, 'Brawler')[1].state).toEqual({ unarmedTrait: 'Strength' });
    expect(byName(c, 'Elementalist')[1].state).toEqual({ element: 'Fire' });
    expect(byName(c, 'Vitality')[1].state).toEqual({ vitalityBenefits: ['hp', 'stress'], vitalityEffectRemoved: true });
    expect(byName(c, 'Banish')[1].state).toEqual({ banishDifficulty: 14 });
  });

  it('maps prayer-dice faces to the declaring source and effect counters to the effect', () => {
    const c = migrated();
    expect(byName(c, 'Prayer Dice')[1].state).toEqual({ 'pool-prayer': [3, 1] });
    expect(sources(c)['effect:lunar'].state).toEqual({ counter: 4 });
    for (const pool of ['effect:p1', 'effect:p2', 'effect:b1']) expect(sources(c)[pool]).toBeUndefined();

    const empty = blank();
    empty.features = [feature('Prayer Dice', { dicePool: { id: 'prayer', label: 'Prayer Dice', count: 2, sides: 4 } })];
    syncAutomationState(empty);
    expect(byName(empty, 'Prayer Dice')[1].state).toEqual({ 'pool-prayer': [] });
  });

  it('maps companion training and effect resources/features without touching legacy fields', () => {
    const c = legacySheet();
    const legacy = JSON.stringify({ companion: c.companion, usage: c.usage, resources: c.resources, effects: c.effects,
      knownStances: c.knownStances, brawlerTrait: c.brawlerTrait, element: c.element,
      vitalityBenefits: c.vitalityBenefits, vitalityEffectRemoved: c.vitalityEffectRemoved });
    syncAutomationState(c);
    expect(JSON.stringify({ companion: c.companion, usage: c.usage, resources: c.resources, effects: c.effects,
      knownStances: c.knownStances, brawlerTrait: c.brawlerTrait, element: c.element,
      vitalityBenefits: c.vitalityBenefits, vitalityEffectRemoved: c.vitalityEffectRemoved })).toBe(legacy);
    expect(sources(c)[`${id(c.features, 'Companion')}/training:aware`]).toEqual({ source: { kind: 'training', name: 'Aware' },
      legacy: true, resources: { aware: 2 }, counters: { source: { used: 1, per: 'longRest' } } });
    expect(sources(c)['effect:glow'].resources).toEqual({ glow: 5 });
    expect(sources(c)['effect:glow/feature:0'].counters).toEqual({ source: { used: 1, per: 'scene' } });
    expect(sources(c)[id(c.features, 'Companion')]).toBeUndefined();
  });

  it('keeps effect resources with non-local IDs legacy-only', () => {
    const c = blank();
    c.effects = [effect({ id: 'borrowed', name: 'Borrowed', resources: [{ id: 'Copycat/Book/charge', label: 'Charge' }] as ActiveEffect['resources'] })];
    c.resources = { 'Copycat/Book/charge': 2 };
    syncAutomationState(c);
    expect(c.automationState).toBeUndefined();
    expect(c.resources).toEqual({ 'Copycat/Book/charge': 2 });
  });

  it('refreshes legacy records from the current legacy fields on every sync', () => {
    const c = migrated();
    c.usage['feat:Rally'] = { used: 0, per: 'session' };
    c.resources!.rally = 0;
    c.element = 'Water';
    c.effects = c.effects.filter(e => e.id !== 'p2');
    syncAutomationState(c);
    expect(byName(c, 'Rally')[1].counters!.source.used).toBe(0);
    expect(byName(c, 'Rally')[1].resources).toEqual({ rally: 0 });
    expect(byName(c, 'Elementalist')[1].state).toEqual({ element: 'Water' });
    expect(byName(c, 'Prayer Dice')[1].state).toEqual({ 'pool-prayer': [3] });
  });
});

describe('isolation between sources and source instances', () => {
  it('scopes equal local IDs to their own source', () => {
    const c = blank();
    c.features = [feature('Rally', { resources: [{ id: 'rally', label: 'Rally' }],
      dicePool: { id: 'prayer', label: 'Prayer', count: 1, sides: 4 } })];
    c.loadout = [card('Copycat', { borrowedCard: { sourceActorId: 'a', sourceActorName: 'A', card: card('Rally', {
      automation: auto({ resources: [{ id: 'Copycat/Rally/rally', label: 'Rally' }],
        dicePool: { id: 'Copycat/Rally/prayer', label: 'Prayer', count: 1, sides: 4 } }) }) } }), card('Rally')];
    c.resources = { rally: 4, 'Copycat/Rally/rally': 1 };
    c.usage = { 'card:Rally': { used: 1, per: 'rest' }, 'card:Copycat/Rally': { used: 0, per: 'longRest' } };
    c.effects = [effect({ id: 'a', name: 'Die', dicePool: 'prayer', counter: { value: 4, max: 4 } }),
      effect({ id: 'b', name: 'Die', dicePool: 'Copycat/Rally/prayer', counter: { value: 2, max: 4 } })];
    syncAutomationState(c);
    const borrowed = `${id(c.loadout, 'Copycat')}/borrowed`;
    expect(sources(c)[id(c.features, 'Rally')]).toMatchObject({ resources: { rally: 4 }, state: { 'pool-prayer': [4] } });
    expect(sources(c)[borrowed]).toMatchObject({ source: { kind: 'borrowed', name: 'Rally' }, resources: { rally: 1 },
      counters: { source: { used: 0, per: 'longRest' } }, state: { 'pool-prayer': [2] } });
    expect(sources(c)[id(c.loadout, 'Rally')].counters).toEqual({ source: { used: 1, per: 'rest' } });
    expect(sources(c)[id(c.loadout, 'Copycat')]).toBeUndefined();
  });

  it('keeps grimoire spells, effects and same-name rows in separate records', () => {
    const c = legacySheet();
    c.effects.push(effect({ id: 'lunar-2', name: 'Waxing', counter: { value: 1, max: 6 } }));
    syncAutomationState(c);
    const grimoire = id(c.loadout, 'Grimoire');
    expect(sources(c)[`${grimoire}/spell:Spark`].counters).toEqual({ source: { used: 1, per: 'rest' } });
    expect(sources(c)[`${grimoire}/spell:Ward`]).toBeUndefined();
    expect(sources(c)['effect:lunar'].state).toEqual({ counter: 4 });
    expect(sources(c)['effect:lunar-2'].state).toEqual({ counter: 1 });
    const [active, carried] = [id(c.activeWeapons, 'Dagger'), id(c.carriedWeapons, 'Dagger')];
    expect(active).not.toBe(carried);
    expect(sources(c)[active]).toEqual(sources(c)[carried]);
    expect(sources(c)[active]).not.toBe(sources(c)[carried]);
  });

  it('keeps grimoire spell state on the spell when the spells are reordered and reloaded', () => {
    const rules = { rules: [{ id: 'limits', trigger: { type: 'passive' }, steps: [{ type: 'counter', id: 'source', max: 1, per: 'rest' }] }] };
    const c = blank();
    c.loadout = [card('Grimoire', { type: 'Grimoire', spells: [{ name: 'Spark', text: '', automation: auto(rules) },
      { name: 'Ward', text: '', automation: auto(rules) }] as DomainCard['spells'] })];
    c.usage = { 'card:Grimoire/Ward': { used: 1, per: 'rest' } };
    syncAutomationState(c);
    const grimoire = id(c.loadout, 'Grimoire');
    expect(sources(c)[`${grimoire}/spell:Ward`].counters).toEqual({ source: { used: 1, per: 'rest' } });
    expect(sources(c)[`${grimoire}/spell:Spark`]).toBeUndefined();

    c.loadout[0].spells!.reverse();
    c.usage = {};
    const reloaded = normalizeSheet(JSON.parse(JSON.stringify(c)), 'Hero');
    syncAutomationState(reloaded);
    expect(reloaded.loadout[0].spells!.map(spell => spell.name)).toEqual(['Ward', 'Spark']);
    expect(sourceInstances(reloaded).filter(instance => instance.kind === 'spell').map(instance => [instance.key, instance.name]))
      .toEqual([[`${grimoire}/spell:Ward`, 'Ward'], [`${grimoire}/spell:Spark`, 'Spark']]);
    expect(sources(reloaded)[`${grimoire}/spell:Ward`].counters).toEqual({ source: { used: 1, per: 'rest' } });
    expect(sources(reloaded)[`${grimoire}/spell:Spark`]).toBeUndefined();
  });

  it('does not share v2 state between two instances of the same source', () => {
    const rules = { rules: [{ steps: [{ type: 'counter', id: 'stab' }] }] };
    const c = blank();
    c.activeWeapons = [weapon('Dagger', rules)];
    c.carriedWeapons = [weapon('Dagger', rules)];
    c.usage = { 'weapon:Dagger:action:x': { used: 1, per: 'rest' } };
    assignInstanceIds(c);
    const [a, b] = [c.activeWeapons[0].instanceId!, c.carriedWeapons[0].instanceId!];
    c.automationState = { version: 1, sources: { [a]: { source: { kind: 'weapon', name: 'Dagger' }, counters: { stab: { used: 2, per: 'scene' } } } } };
    syncAutomationState(c);
    expect(sources(c)[a].counters).toEqual({ stab: { used: 2, per: 'scene' } });
    expect(sources(c)[b]).toBeUndefined();
    sources(c)[b] = { source: { kind: 'weapon', name: 'Dagger' }, counters: { stab: { used: 0, per: 'scene' } } };
    syncAutomationState(c);
    expect(sources(c)[a].counters!.stab.used).toBe(2);
    expect(sources(c)[b].counters!.stab.used).toBe(0);
  });
});

describe('record retention and v2 seeding', () => {
  it('drops absent legacy records, retains absent non-legacy records, and keeps v1 non-legacy records', () => {
    const c = blank();
    c.features = [feature('Rally')];
    c.usage = { 'feat:Rally': { used: 1, per: 'rest' } };
    assignInstanceIds(c);
    const rally = c.features[0].instanceId!;
    c.automationState = { version: 1, sources: {
      'effect:gone': { source: { kind: 'effect', name: 'Gone' }, state: { counter: 2 } },
      'feat-00000000': { source: { kind: 'feature', name: 'Removed' }, legacy: true, counters: { source: { used: 1, per: 'rest' } } },
      [rally]: { source: { kind: 'feature', name: 'Renamed' }, counters: { source: { used: 0, per: 'scene' } } },
    } };
    syncAutomationState(c);
    expect(Object.keys(sources(c))).toEqual([rally, 'effect:gone']);
    expect(sources(c)[rally]).toEqual({ source: { kind: 'feature', name: 'Renamed' }, counters: { source: { used: 0, per: 'scene' } } });
    expect(sources(c)['effect:gone'].state).toEqual({ counter: 2 });
  });

  it('seeds only declared v2 slots when absent and never overwrites existing values', () => {
    const c = blank();
    c.features = [feature('Elemental', { rules: [
      { steps: [{ type: 'resource', id: 'charges' }, { type: 'counter', id: 'action-zap' }, { type: 'state', id: 'element' },
        { type: 'branch', then: [{ type: 'setMode', group: 'stance' }, { type: 'state', id: 'nested' }] }] },
    ], stances: [{ name: 'Reliable' }] })];
    c.resources = { charges: 2 };
    c.usage = { 'feat:Elemental:action:zap': { used: 1, per: 'rest' }, 'feat:Elemental': { used: 1, per: 'rest' } };
    c.element = 'Fire';
    c.knownStances = ['Reliable'];
    c.effects = [effect({ id: 'st', name: 'Reliable', stance: true })];
    syncAutomationState(c);
    const key = c.features[0].instanceId!;
    expect(sources(c)[key]).toEqual({ source: { kind: 'feature', name: 'Elemental' }, resources: { charges: 2 },
      counters: { 'action-zap': { used: 1, per: 'rest' } }, state: { element: 'Fire' }, modes: { stance: { mode: 'Reliable', effect: 'st' } } });

    c.element = 'Water';
    c.resources = { charges: 0 };
    sources(c)[key].state!.custom = 'kept';
    delete sources(c)[key].modes;
    syncAutomationState(c);
    expect(sources(c)[key]).toMatchObject({ resources: { charges: 2 }, state: { element: 'Fire', custom: 'kept' },
      modes: { stance: { mode: 'Reliable', effect: 'st' } } });
  });

  it('replaces a legacy-flagged record when its source becomes v2 and creates no empty v2 record', () => {
    const c = blank();
    c.features = [feature('Elemental', { rules: [{ steps: [{ type: 'state', id: 'element' }] }] }), feature('Quiet', { rules: [] })];
    c.element = 'Fire';
    assignInstanceIds(c);
    const key = c.features[0].instanceId!;
    c.automationState = { version: 1, sources: { [key]: { source: { kind: 'feature', name: 'Elemental' }, legacy: true,
      state: { element: 'Air', unarmedTrait: 'Strength' } } } };
    syncAutomationState(c);
    expect(sources(c)).toEqual({ [key]: { source: { kind: 'feature', name: 'Elemental' }, state: { element: 'Fire' } } });
  });
});

describe('invalid and newer saved state', () => {
  it('preserves malformed state unchanged while still assigning row IDs', () => {
    const c = legacySheet();
    const bad = { version: 1, sources: { x: { source: { kind: 'feature', name: 'X' }, bogus: 1 } } };
    c.automationState = bad as unknown as AutomationState;
    const problem = syncAutomationState(c);
    expect(c.automationState).toBe(bad);
    expect(c.automationState).toEqual({ version: 1, sources: { x: { source: { kind: 'feature', name: 'X' }, bogus: 1 } } });
    expect(c.features[0].instanceId).toMatch(/^feat-/);
    expect(readAutomationState(c)).toBeUndefined();
    expect(problem).toBe(automationStateProblem(c));
    expect(problem).toContain('invalid at /sources/x/bogus: is not a supported field');
    expect(problem).toContain('repair or remove that value');
    expect(normalizeSheet(JSON.parse(JSON.stringify(c)), 'Hero').automationState).toEqual(bad);
  });

  it('preserves state from a newer version with an actionable message showing both versions', () => {
    const c = legacySheet();
    const newer = { version: 2, sources: { future: { anything: true } } };
    c.automationState = newer as unknown as AutomationState;
    const problem = syncAutomationState(c);
    expect(c.automationState).toBe(newer);
    expect(problem).toBe(automationStateProblem(c));
    expect(problem).toMatch(/uses version 2, but this app supports version 1\..*update the app/);
  });

  const valid = (): AutomationState => ({ version: 1, sources: { 'feat-1': { source: { kind: 'feature', name: 'Summoner' },
    resources: { r: 1 }, counters: { c: { used: 0, per: 'session' } }, state: { s: [1, 2], flag: false, label: '' },
    entities: [{ id: 'wolf-1', kind: 'wolf', name: 'Wolf', stats: { hp: 3, attack_bonus: 1 } }],
    modes: { stance: { mode: 'Reliable', effect: 'effect-1' } } } } });

  it('accepts every generic structure, including entities', () => {
    expect(validateAutomationState(valid())).toEqual(valid());
  });

  it.each([
    ['/extra', (s: Record<string, any>) => { s.extra = 1; }],
    ['/version', (s: Record<string, any>) => { s.version = 0; }],
    ['/sources/feat-1/bogus', (s: Record<string, any>) => { s.sources['feat-1'].bogus = 1; }],
    ['/sources/feat-1/source/kind', (s: Record<string, any>) => { s.sources['feat-1'].source.kind = 'class'; }],
    ['/sources/feat-1/legacy', (s: Record<string, any>) => { s.sources['feat-1'].legacy = false; }],
    ['/sources/feat-1/resources/bad id', (s: Record<string, any>) => { s.sources['feat-1'].resources['bad id'] = 1; }],
    ['/sources/feat-1/resources/r', (s: Record<string, any>) => { s.sources['feat-1'].resources.r = Infinity; }],
    ['/sources/feat-1/counters/c/used', (s: Record<string, any>) => { s.sources['feat-1'].counters.c.used = -1; }],
    ['/sources/feat-1/counters/c/per', (s: Record<string, any>) => { s.sources['feat-1'].counters.c.per = 'daily'; }],
    ['/sources/feat-1/state/s/1', (s: Record<string, any>) => { s.sources['feat-1'].state.s = [1, 'two']; }],
    ['/sources/feat-1/state/s', (s: Record<string, any>) => { s.sources['feat-1'].state.s = { nested: 1 }; }],
    ['/sources/feat-1/entities/1/id', (s: Record<string, any>) => { s.sources['feat-1'].entities.push({ ...s.sources['feat-1'].entities[0] }); }],
    ['/sources/feat-1/entities/0/stats/9bad', (s: Record<string, any>) => { s.sources['feat-1'].entities[0].stats['9bad'] = 1; }],
    ['/sources/feat-1/entities/0/name', (s: Record<string, any>) => { s.sources['feat-1'].entities[0].name = ' '; }],
    ['/sources/feat-1/modes/stance/effect', (s: Record<string, any>) => { s.sources['feat-1'].modes.stance.effect = ''; }],
    ['/sources/feat-1/state/__proto__', (s: Record<string, any>) => { s.sources['feat-1'].state = JSON.parse('{"__proto__":1}'); }],
    [`/sources/${'k'.repeat(301)}`, (s: Record<string, any>) => { s.sources['k'.repeat(301)] = s.sources['feat-1']; }],
  ])('rejects invalid state at %s', (path, mutate) => {
    const state = valid() as unknown as Record<string, any>;
    mutate(state);
    expect(() => validateAutomationState(state)).toThrow(AutomationStateError);
    try { validateAutomationState(state); } catch (e) { expect((e as AutomationStateError).path).toBe(path); }
  });
});

describe('state source limit', () => {
  const ticks = (from: number, count: number) => Array.from({ length: count }, (_, i) =>
    effect({ id: `tick-${from + i}`, name: 'Tick', counter: { value: 1, max: 6 } }));

  it('writes exactly the limit and keeps every saved record unchanged when a refresh would exceed it', () => {
    const rules = { rules: [{ id: 'limits', trigger: { type: 'passive' }, steps: [{ type: 'counter', id: 'source', max: 1, per: 'longRest' }] }] };
    const c = blank();
    c.inventory = [{ name: 'Charm', type: 'gear', qty: 1, automation: auto(rules) }];
    c.usage = { 'item:Charm': { used: 1, per: 'longRest' } };
    syncAutomationState(c);
    const charm = c.inventory[0].instanceId!;
    c.inventory = [];
    c.usage = {};
    c.effects = ticks(0, MAX_STATE_SOURCES - 1);
    expect(syncAutomationState(c)).toBeUndefined();
    expect(Object.keys(sources(c))).toHaveLength(MAX_STATE_SOURCES);
    expect(sources(c)[charm].counters).toEqual({ source: { used: 1, per: 'longRest' } });
    expect(validateAutomationState(c.automationState)).toEqual(c.automationState);

    const before = c.automationState;
    const json = JSON.stringify(before);
    c.effects[0].counter!.value = 5;
    c.effects.push(...ticks(MAX_STATE_SOURCES, 1));
    const problem = syncAutomationState(c);
    expect(problem).toBe(`Automation state was not updated: ${MAX_STATE_SOURCES + 1} sources need saved state, more than the limit of `
      + `${MAX_STATE_SOURCES}. The previously saved state is kept unchanged; remove unused features, cards, equipment, items or `
      + 'effects, then save again.');
    expect(c.automationState).toBe(before);
    expect(JSON.stringify(c.automationState)).toBe(json);
    expect(normalizeSheet(JSON.parse(JSON.stringify(c)), 'Hero').automationState).toEqual(before);

    c.effects.splice(1, 1);
    expect(syncAutomationState(c)).toBeUndefined();
    expect(Object.keys(sources(c))).toHaveLength(MAX_STATE_SOURCES);
    expect(sources(c)[charm].counters).toEqual({ source: { used: 1, per: 'longRest' } });
    expect(sources(c)['effect:tick-0'].state).toEqual({ counter: 5 });
    expect(sources(c)[`effect:tick-${MAX_STATE_SOURCES}`].state).toEqual({ counter: 1 });
  });
});

describe('per-source state map limit', () => {
  const ids = (count: number) => Array.from({ length: count }, (_, i) => `r${i}`);
  const holder = (count: number) => {
    const c = blank();
    c.features = [feature('Hoard', { resources: ids(count).map(id => ({ id, label: id })) })];
    c.resources = Object.fromEntries(ids(count).map((id, i) => [id, i]));
    return c;
  };

  it('writes a map of exactly the limit and keeps the saved state with a visible problem one entry above it', () => {
    const c = holder(MAX_STATE_ITEMS);
    expect(syncAutomationState(c)).toBeUndefined();
    const record = Object.values(sources(c))[0];
    expect(Object.keys(record.resources!)).toHaveLength(MAX_STATE_ITEMS);
    expect(validateAutomationState(c.automationState)).toEqual(c.automationState);

    const before = c.automationState;
    const json = JSON.stringify(before);
    const over = holder(MAX_STATE_ITEMS + 1);
    over.features[0].instanceId = c.features[0].instanceId;
    over.automationState = before;
    expect(syncAutomationState(over)).toBe(`Automation state was not updated: Hoard would need ${MAX_STATE_ITEMS + 1} saved resources entries, `
      + `more than the limit of ${MAX_STATE_ITEMS}. The previously saved state is kept unchanged; remove unused resources, counters or state `
      + 'from that source, then save again.');
    expect(over.automationState).toBe(before);
    expect(JSON.stringify(over.automationState)).toBe(json);
  });

  it('does not truncate a fresh state either: nothing is written and no state appears', () => {
    const c = holder(MAX_STATE_ITEMS + 1);
    expect(syncAutomationState(c)).toContain('more than the limit of 1000');
    expect(c.automationState).toBeUndefined();
  });

  it('keeps every saved v2 record when a declared slot would push its map over the limit', () => {
    const declared = (count: number) => ({ rules: [{ id: 'hoard', trigger: { type: 'passive' },
      steps: ids(count).map(id => ({ type: 'resource', id, label: id, initial: 0 })) }] });
    const c = blank();
    c.inventory = [{ name: 'Hoard', type: 'gear', qty: 1, automation: auto(declared(MAX_STATE_ITEMS)) }];
    c.resources = Object.fromEntries(ids(MAX_STATE_ITEMS).map(id => [id, 1]));
    expect(syncAutomationState(c)).toBeUndefined();
    expect(Object.keys(Object.values(sources(c))[0].resources!)).toHaveLength(MAX_STATE_ITEMS);

    const before = c.automationState;
    const json = JSON.stringify(before);
    c.inventory[0].automation = auto(declared(MAX_STATE_ITEMS + 1));
    c.resources.extra = 1;
    c.resources[`r${MAX_STATE_ITEMS}`] = 1;
    expect(syncAutomationState(c)).toContain(`would need ${MAX_STATE_ITEMS + 1} saved resources entries`);
    expect(c.automationState).toBe(before);
    expect(JSON.stringify(c.automationState)).toBe(json);
  });

  it('validates every per-source map at exactly the limit and rejects one above it', () => {
    const record = (patch: Record<string, unknown>) => ({ version: AUTOMATION_STATE_VERSION,
      sources: { 'feat-1': { source: { kind: 'feature', name: 'X' }, ...patch } } });
    const map = (count: number, value: unknown) => Object.fromEntries(ids(count).map(id => [id, value]));
    const entities = (count: number) => ids(count).map(id => ({ id, kind: 'wolf', name: 'Wolf', stats: {} }));
    const cases: Array<[string, (count: number) => unknown]> = [
      ['resources', count => record({ resources: map(count, 1) })],
      ['counters', count => record({ counters: map(count, { used: 1, per: 'scene' }) })],
      ['state', count => record({ state: map(count, 1) })],
      ['modes', count => record({ modes: map(count, { mode: 'a' }) })],
      ['entities', count => record({ entities: entities(count) })],
    ];
    for (const [section, make] of cases) {
      expect(() => validateAutomationState(make(MAX_STATE_ITEMS)), section).not.toThrow();
      expect(() => validateAutomationState(make(MAX_STATE_ITEMS + 1)), section).toThrow(AutomationStateError);
    }
    const many = (count: number) => ({ version: AUTOMATION_STATE_VERSION, sources: Object.fromEntries(Array.from({ length: count },
      (_, i) => [`k${i}`, { source: { kind: 'feature', name: 'X' } }])) });
    expect(() => validateAutomationState(many(MAX_STATE_SOURCES))).not.toThrow();
    expect(() => validateAutomationState(many(MAX_STATE_SOURCES + 1))).toThrow(AutomationStateError);
  });
});

describe('load and save', () => {
  const stubBrowser = () => {
    vi.stubGlobal('window', globalThis);
    vi.stubGlobal('document', { addEventListener: vi.fn(), dispatchEvent: vi.fn() });
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify({ categories: [] }))));
  };
  const legacyStored = () => {
    const c = blank();
    c.features = [feature('Rally', { resources: [{ id: 'rally', label: 'Rally' }] })];
    c.resources = { rally: 2 };
    c.usage = { 'feat:Rally': { used: 1, per: 'rest' } };
    return JSON.parse(JSON.stringify(c)) as CharacterSheet;
  };

  it('writes the migration once and treats the saved migrated sheet as an unchanged baseline', async () => {
    stubBrowser();
    vi.mocked(getSheet).mockResolvedValue({ sheet: legacyStored() });
    vi.mocked(saveSheet).mockResolvedValue(undefined);
    const loaded = await loadCharacter('migrate', 'Hero');
    expect(byName(loaded, 'Rally')[1].resources).toEqual({ rally: 2 });
    await autosave('migrate', loaded, vi.fn()).flush();
    expect(saveSheet).toHaveBeenCalledTimes(1);
    const saved = JSON.parse(vi.mocked(saveSheet).mock.calls[0][2] as string) as CharacterSheet;
    expect(saved.features[0].instanceId).toBe(loaded.features[0].instanceId);
    expect(saved.automationState).toEqual(loaded.automationState);
    expect(saved.usage).toEqual({ 'feat:Rally': { used: 1, per: 'rest' } });

    vi.mocked(saveSheet).mockClear();
    vi.mocked(getSheet).mockResolvedValue({ sheet: saved });
    const reloaded = await loadCharacter('migrate', 'Hero');
    await autosave('migrate', reloaded, vi.fn()).flush();
    expect(saveSheet).not.toHaveBeenCalled();
  });

  it('refreshes the mirror before an autosave writes changed legacy fields', async () => {
    stubBrowser();
    vi.mocked(getSheet).mockResolvedValue({ sheet: normalizeSheet(legacyStored(), 'Hero') });
    vi.mocked(saveSheet).mockResolvedValue(undefined);
    const loaded = await loadCharacter('mirror', 'Hero');
    const save = autosave('mirror', loaded, vi.fn());
    loaded.usage['feat:Rally'] = { used: 0, per: 'rest' };
    loaded.resources!.rally = 5;
    await save.flush();
    const saved = JSON.parse(vi.mocked(saveSheet).mock.calls.at(-1)![2] as string) as CharacterSheet;
    expect(byName(saved, 'Rally')[1]).toMatchObject({ resources: { rally: 5 }, counters: { source: { used: 0, per: 'rest' } } });
  });

  it.each([
    ['invalid', { version: 1, sources: { x: { source: { kind: 'feature', name: 'X' }, bogus: 1 } } },
      /^Hero: Saved automation state is invalid at \/sources\/x\/bogus: is not a supported field\. .*repair or remove that value/],
    ['newer', { version: 2, sources: { future: { anything: true } } },
      /^Hero: Saved automation state uses version 2, but this app supports version 1\. .*update the app/],
  ])('reports %s stored state once through the load warning and saves it unchanged', async (kind, state, message) => {
    stubBrowser();
    const stored = legacyStored();
    stored.automationState = structuredClone(state) as unknown as AutomationState;
    vi.mocked(getSheet).mockResolvedValue({ sheet: stored });
    vi.mocked(saveSheet).mockResolvedValue(undefined);
    const warnings: string[] = [];
    const loaded = await loadCharacter(`bad-${kind}`, 'Hero', warning => warnings.push(warning));
    expect(warnings).toHaveLength(1);
    expect(warnings[0]).toMatch(message);
    expect(loaded.automationState).toEqual(state);
    expect(loaded.features[0].instanceId).toMatch(/^feat-\d+$/);

    const onError = vi.fn();
    const save = autosave(`bad-${kind}`, loaded, onError);
    loaded.resources!.rally = 4;
    await save.flush();
    expect(onError).not.toHaveBeenCalled();
    const saved = JSON.parse(vi.mocked(saveSheet).mock.calls.at(-1)![2] as string) as CharacterSheet;
    expect(saved.automationState).toEqual(state);
    expect(saved.resources).toEqual({ rally: 4 });
    expect(saved.features[0].instanceId).toBe(loaded.features[0].instanceId);
  });

  it('reports a new state problem from autosave once and stays quiet until it changes', async () => {
    stubBrowser();
    vi.mocked(getSheet).mockResolvedValue({ sheet: legacyStored() });
    vi.mocked(saveSheet).mockResolvedValue(undefined);
    const warnings: string[] = [];
    const loaded = await loadCharacter('later-bad', 'Hero', warning => warnings.push(warning));
    expect(warnings).toEqual([]);
    const onError = vi.fn();
    const save = autosave('later-bad', loaded, onError);
    await save.flush();
    loaded.automationState = { version: 3, sources: {} } as unknown as AutomationState;
    loaded.resources!.rally = 1;
    await save.flush();
    loaded.resources!.rally = 0;
    await save.flush();
    expect(onError).toHaveBeenCalledTimes(1);
    expect(onError.mock.calls[0][0]).toMatch(/uses version 3, but this app supports version 1/);
    expect(JSON.parse(vi.mocked(saveSheet).mock.calls.at(-1)![2] as string).automationState).toEqual({ version: 3, sources: {} });
  });
});
