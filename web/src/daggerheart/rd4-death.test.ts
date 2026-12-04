// Task RD4: death moves in v2. The death resolution stays code-owned (`death.ts`, `death-view.ts`, the host's `DeathMoves`); the
// sources configure it with a `deathMove` declaration (v1 `Automation.deathMove`), a death-move action opens the core dialog
// (v1 `ActionDef.deathMove`), the Doomsday Potion runs on primitives (v1 `doomsday`) and Life Ward gives a ward effect that declares
// `deathMove {kind: "lifeWard"}` (v1 `EffectDef.lifeWard`). Every entry RD4 made live was compared with its archived v1 original;
// since the v1 engine is retired (task M2) the v2 results it matched are pinned as literals and snapshots.
// The batches are pinned in `rd4-death-batches.json`, which `AutomationBatchRD4Test` replays against the host.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { buildBatch } from '../automation-v2/batch';
import { convertV1Automation } from '../automation-v2/convert-v1';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import type { ActorSnapshot } from '../automation-v2/evaluate';
import { runRule, type RuntimeSource } from '../automation-v2/runtime';
import type { Automation, Category } from '../automation-v2/schema';
import { actionReport } from '../automation-v2/surfaces';
import { missingStepTexts } from '../automation-v2/validate';
import { installFakeDom, settle, type FakeElement } from '../automation-v2/test-dom';
import { syncAutomationState } from './automation-state';
import { cardFrom, type CompendiumEntry } from './compendium';
import { mockCharacter, type CharacterSheet } from './data';
import { syncDeathState } from './death';
import type { Automation as V1Automation } from '../automation-v2/v1-types';
import { applyLinkedActors, v2HostSheetOptions, type LinkedActors } from './v2-host';
import { deathMoveStep } from './v2-sheet';
import { renderSheetView, SheetBus } from './view';
import type { LinkedActor } from '../protocol';

type Entry = CompendiumEntry & { id: string; name: string; automation?: V1Automation;
  features?: Array<{ name: string; text?: string; automation?: V1Automation }> };
const v1Entry = (file: string, id: string): Entry => (JSON.parse(v1CatalogText(file)).entries as Entry[]).find(item => item.id === id)!;
const liveEntry = (file: string, id: string): Entry => (JSON.parse(liveCatalogText(file)).entries as Entry[]).find(item => item.id === id)!;
const isV2 = (automation: unknown) => typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

function bare(name = 'Aria'): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.activeArmor = undefined; c.name = name; c.level = 3;
  c.hp.on = 0; c.hp.slots = 6; c.stress.on = 0; c.stress.slots = 6; c.hope.on = 2; c.hope.slots = 6; c.hope.total = 6;
  c.armorTrack.on = 0; c.armorTrack.slots = 3; c.scars = 0; c.permanentHp = 0;
  return c;
}

type Slot = 'feature' | 'card' | 'armor' | 'item' | 'consumable' | 'heritage';
/** Places a catalog entry (or one of its features) on the sheet as the compendium does. */
function place(c: CharacterSheet, slot: Slot, entry: Entry, feature?: string): void {
  const source = feature ? entry.features!.find(item => item.name === feature)! : entry;
  switch (slot) {
    case 'feature': c.features.push({ source: entry.name, name: source.name, text: source.text ?? '', automation: structuredClone(source.automation) }); break;
    case 'heritage': c.heritage.push({ source: `Transformation - ${entry.name}`, name: source.name, text: source.text ?? '', automation: structuredClone(source.automation) }); break;
    case 'card': c.loadout.push(cardFrom(structuredClone(entry), c)); break;
    case 'armor': c.activeArmor = { name: entry.name, score: 7, major: 13, severe: 35, automation: structuredClone(entry.automation) } as never; break;
    case 'item': c.inventory.push({ name: entry.name, note: '', type: 'gear', qty: 1, automation: structuredClone(entry.automation) }); break;
    case 'consumable': c.inventory.push({ name: entry.name, note: '', type: 'consumable', qty: 2, capped: true, automation: structuredClone(entry.automation) }); break;
  }
}

function v2Source(c: CharacterSheet, name: string): RuntimeSource {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  const source = sources.find(item => item.name === name);
  expect(source, name).toBeTruthy();
  return source!;
}

/** The live entries with a death-move action, where the sheet holds them, and their v1 button text. */
const DEATH_ACTIONS: Array<{ file: string; id: string; slot: Slot; feature?: string; button: string; move: string; uses?: boolean }> = [
  { file: 'armor', id: 'hallowed-heroplate', slot: 'armor', button: 'Blessed', move: 'risk', uses: true },
  { file: 'domain-cards', id: 'battle-hardened', slot: 'card', button: 'Instead of death move: clear HP', move: 'battleHardened', uses: true },
  { file: 'domain-cards', id: 'unbreakable', slot: 'card', button: 'At last HP: clear HP', move: 'unbreakable' },
  { file: 'consumables', id: 'cathartoid-egg', slot: 'consumable', button: 'Break egg (death move)', move: 'egg' },
  { file: 'classes', id: 'blood-hunter-order-of-the-ghost-slayer-mastery', slot: 'feature', feature: 'Spectral Form', button: 'Death move', move: 'spectral' },
];

/** The death-state cases v1's actionBlocker reads, and spent uses (v1 usage, the v2 source counter). */
const STATES: Array<{ name: string; apply: (c: CharacterSheet) => void; spent?: boolean }> = [
  { name: 'every HP marked', apply: c => { c.hp.on = 6; } },
  { name: 'an HP unmarked', apply: c => { c.hp.on = 5; } },
  { name: 'every HP permanently marked', apply: c => { c.hp.on = 6; c.permanentHp = 6; } },
  { name: 'a pending Risk It All recovery', apply: c => { c.hp.on = 6; c.pendingDeathRoll = { id: 1, ts: 2 }; } },
  { name: 'the source\'s use spent', apply: c => { c.hp.on = 6; }, spent: true },
];

describe('RD4 death-move actions (v1 routeDeathAction)', () => {
  function sheet(item: typeof DEATH_ACTIONS[number], live: boolean, state: typeof STATES[number]): CharacterSheet {
    const c = bare();
    place(c, item.slot, live ? liveEntry(item.file, item.id) : v1Entry(item.file, item.id), item.feature);
    state.apply(c);
    expect(syncAutomationState(c)).toBeUndefined();
    if (state.spent && item.uses) {
      if (!live) c.usage = { [item.slot === 'armor' ? `armor:${c.activeArmor!.name}` : `card:${c.loadout[0].name}`]: { used: 1, per: 'longRest' } };
      else {
        const source = sheetSources(c).sources.find(item => item.automation.rules.some(rule => deathMoveStep(rule)))!;
        c.automationState ??= { version: 1, sources: {} };
        c.automationState.sources[source.key] = { source: { kind: item.slot === 'armor' ? 'armor' : 'card', name: source.name },
          counters: { source: { used: 1, per: 'longRest' } } };
      }
    }
    return c;
  }

  async function press(c: CharacterSheet, text: string) {
    const { body } = installFakeDom();
    const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onV2Commit: async () => true,
      onDeathMove: async () => undefined, onDeathOptions: async () => ({ undying: false, bonuses: [], options: ['blaze', 'avoid', 'risk',
        'spectral', 'egg', 'battleHardened', 'unbreakable'].map(move => ({ move, label: move })) }) }) as unknown as FakeElement;
    await settle();
    let button = root.querySelectorAll('button').find(item => item.text() === text);
    for (const tab of ['Domain Cards', 'Loot', 'Equipment']) {
      if (button) break;
      await root.querySelectorAll('button').find(item => item.text() === tab)!.click();
      await settle();
      button = root.querySelectorAll('button').find(item => item.text() === text);
    }
    expect(button, text).toBeTruthy();
    const view = { disabled: button!.disabled, title: button!.title, chosen: undefined as string | undefined };
    if (!button!.disabled) {
      await button!.click();
      await settle();
      const dialog = body.querySelectorAll('div').find(item => item.ariaLabel === 'Death move' && item.role === 'dialog');
      view.chosen = dialog?.querySelector('select')?.value;
    }
    return view;
  }

  it.each(DEATH_ACTIONS.flatMap(item => STATES.filter(state => !state.spent || item.uses).map(state => [item.id, state.name, item, state] as const)))(
    '%s with %s: the same button, blocker and dialog move as v1', async (_id, _state, item, state) => {
      // Task M2: the v1 engine is gone; the v2 result, which equalled v1's (task RD4), is pinned as a snapshot.
      const v2 = await press(sheet(item, true, state), item.button);
      expect(v2).toMatchSnapshot();
      expect(v2.disabled).toBe(state.name !== 'every HP marked');
      if (!v2.disabled) expect(v2.chosen).toBe(item.move);
    });

  it('converts each v1 death action to a deathMove step of that move, after a deferred use of the source\'s limit', () => {
    for (const item of DEATH_ACTIONS) {
      const v1 = v1Entry(item.file, item.id);
      const live = liveEntry(item.file, item.id);
      const v1Automation = item.feature ? v1.features!.find(f => f.name === item.feature)!.automation! : v1.automation!;
      const liveAutomation = (item.feature ? live.features!.find(f => f.name === item.feature)!.automation : live.automation) as unknown as Automation;
      const actions = [...v1Automation.actions ?? [], ...v1Automation.conditionalActions ?? []].filter(action => action.deathMove);
      const rules = liveAutomation.rules.filter(rule => deathMoveStep(rule));
      expect(rules.map(rule => [rule.id, deathMoveStep(rule)!.move])).toEqual(actions.map(action => [`action-${action.id}`, action.deathMove]));
      for (const rule of rules)
        expect(rule.steps.filter(step => step.type === 'use')).toEqual(v1Automation.uses ? [{ type: 'use', counter: 'source', deferred: true }] : []);
    }
  });
});

describe('RD4 death-move declarations (v1 Automation.deathMove, read by the host)', () => {
  /** Every v1 source that declares a death move, with the live copy beside it. */
  function pairs(): Array<{ name: string; v1: V1Automation; live: Automation }> {
    const out: Array<{ name: string; v1: V1Automation; live: Automation }> = [];
    for (const file of ['armor', 'classes', 'consumables', 'domain-cards', 'items', 'transformations']) {
      const live = JSON.parse(liveCatalogText(file)).entries as Entry[];
      for (const entry of JSON.parse(v1CatalogText(file)).entries as Entry[]) {
        const current = live.find(item => item.id === entry.id)!;
        for (const [source, copy] of [[entry, current], ...(entry.features ?? []).map(feature => [feature, current.features!.find(item => item.name === feature.name)!])] as const)
          if (source.automation?.deathMove) out.push({ name: source.name, v1: source.automation, live: copy.automation as unknown as Automation });
      }
    }
    return out;
  }

  it('makes every death-move source live with v1\'s kind, moves and bonus, and the source\'s use as its counter', () => {
    const found = pairs();
    expect(found.map(item => item.name).sort()).toEqual(['Battle-Hardened','Cathartoid Egg', 'Hallowed Heroplate', 'Life Ward',
      'Mask of the Dance Master', 'Phoenix Feather', 'Reliquary of the Sightless Saint', 'Spectral Form', 'Unbreakable', 'Won’t Stay Dead'].sort());
    for (const item of found) {
      expect(isV2(item.live), item.name).toBe(true);
      const declarations = item.live.rules.flatMap(rule => rule.steps.filter(step => step.type === 'deathMove' && step.kind !== undefined)
        .map(step => ({ rule, step })));
      if (item.v1.deathMove!.kind === 'lifeWard') { expect(declarations, item.name).toEqual([]); continue; }
      expect(declarations, item.name).toHaveLength(1);
      const [{ rule, step }] = declarations;
      expect([rule.trigger.type, rule.condition]).toEqual(['passive', undefined]);
      // Task TX3c: with every text its kind shows (the converter writes them).
      const { texts, ...declared } = step as Extract<typeof step, { type: 'deathMove' }>;
      expect(declared).toEqual({ type: 'deathMove', ...item.v1.deathMove, ...item.v1.uses && { counter: 'source' } });
      expect(missingStepTexts(step), item.name).toEqual([]);
      if (item.v1.deathMove!.kind === 'hopeBonus') expect(texts).toBeUndefined();
      if (item.v1.uses) expect(item.live.rules.flatMap(rule => rule.steps).find(found => found.type === 'counter' && found.id === 'source'))
        .toEqual({ type: 'counter', id: 'source', ...item.v1.uses });
    }
  });

  it('keeps the Mask token gain\'s table confirmation and its capped pool, as v1\'s sheet does', async () => {
    const live = bare();
    place(live, 'item', liveEntry('items', 'mask-of-the-dance-master'));
    expect(syncAutomationState(live)).toBeUndefined();
    const rule = v2Source(live, 'Mask of the Dance Master').automation.rules.find(item => item.id === 'action-gain-token')!;
    expect(rule.presentation?.confirm).toBe('Confirm at the table that you have earned this Mask token.');
    // v1 gained one token, capped at its pool's max of 4.
    for (const [tokens, after] of [[0, 1], [3, 4], [4, 4]]) {
      live.resources = { 'death-mask': tokens };
      const sources = sheetSources(live).sources;
      const result = await runRule(sheetContext(live, { sources }), v2Source(live, 'Mask of the Dance Master'), rule.id);
      if (result.status !== 'completed') throw new Error(JSON.stringify(result));
      expect(result.state.pools?.['death-mask']).toBe(after);
    }
  });
});

  /** A Doomsday case: the sheet before, and per Hope slot its first d12 and (when marked) its second. */
  interface Case { name: string; setup: (c: CharacterSheet) => void; first: number[]; second: number[] }
  const CASES: Case[] = [
    { name: 'the third slot rolls a 12 after a marked slot', setup: c => { c.hp.on = 3; c.stress.on = 2; c.hope.on = 1; },
      first: [3, 7, 12, 9, 9, 9], second: [5] },
    { name: 'no slot rolls a 12', setup: c => { c.hp.on = 2; c.hope.on = 0; }, first: [1, 2, 3, 4, 5, 6], second: [] },
    { name: 'a marked slot\'s second die is the 12', setup: c => { c.hp.on = 5; c.stress.on = 6; c.hope.on = 2; },
      first: [4, 2, 2, 2, 2, 2], second: [12, 1] },
    { name: 'the first slot rolls a 12', setup: c => { c.hp.on = 6; c.hope.on = 6; }, first: [12, 1, 1, 1, 1, 1], second: [1, 1, 1, 1, 1, 1] },
    { name: 'the healing floor keeps permanently marked HP', setup: c => { c.hp.on = 5; c.permanentHp = 2; c.hope.on = 0; },
      first: [11, 12, 1, 1, 1, 1], second: [] },
    { name: 'scars leave fewer slots to roll', setup: c => { c.scars = 4; c.hope.slots = 2; c.hope.on = 1; }, first: [6, 8], second: [12] },
    { name: 'no Hope slots are left', setup: c => { c.scars = 6; c.hope.slots = 0; c.hope.on = 0; }, first: [], second: [] },
  ];

  function doomSheet(setup: (c: CharacterSheet) => void): CharacterSheet {
    const c = bare();
    setup(c);
    syncDeathState(c);
    place(c, 'consumable', liveEntry('consumables', 'doomsday-potion'));
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  /** The drinker's state after a v2 drink (the values v1's rollDoomsday left, task RD4). */
  function after(result: Awaited<ReturnType<typeof v2Drink>>['result']) {
    const actor = result.state.actors[Object.keys(result.state.actors)[0]] as ActorSnapshot;
    return { hp: actor.tracks.hp.marked, stress: actor.tracks.stress.marked, scars: actor.tracks.scars!.marked,
      hope: actor.tracks.hope.current, slots: actor.tracks.hope.max, effects: actor.effects.map(effect => effect.key) };
  }

  async function v2Drink(c: CharacterSheet, item: Case) {
    const slots = c.hope.slots;
    const faces = [...Array.from({ length: slots }, (_, i) => item.first[i] ?? 1), ...Array.from({ length: slots }, (_, i) => item.second[i] ?? 1)];
    const sources = sheetSources(c).sources;
    const source = v2Source(c, 'Doomsday Potion');
    const ctx = { ...sheetContext(c, { sources }), rollDie: () => faces.shift() ?? 1, createId: () => 'doomsday-effect' };
    const before = structuredClone(ctx.state);
    const rule = source.automation.rules.find(item => item.id === 'action-drink')!;
    const result = await runRule(ctx, source, rule.id);
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    return { ctx, source, rule, result, before, sources, lines: actionReport(ctx, source, rule, result, { actor: c.name }).lines };
  }

describe('RD4 Doomsday Potion (v1 rollDoomsday)', () => {
  // Task M2: v1's rollDoomsday is gone; the v2 lines and sheet, which equalled v1's (task RD4), are pinned as a snapshot (and
  // three cases' sheets as v1's values in rd4-death-batches.json, below).
  it.each(CASES.map(item => [item.name, item] as const))('%s: the same sheet and report lines as v1', async (_name, item) => {
    const v2 = doomSheet(item.setup);
    const { result, lines } = await v2Drink(v2, item);
    expect(lines.length).toBeGreaterThan(0);
    expect({ lines, sheet: after(result) }).toMatchSnapshot();
    // v1 then uses up one potion (useConsumableUnit); the v2 run consumes it in the same commit.
    expect(result.operations.filter(op => op.type === 'consumeItem')).toHaveLength(1);
  });

  it('applies the Invincible effect v1 adds: doubled Proficiency and immunity to all damage until the end of the scene', async () => {
    const item = CASES[0];
    const v2 = doomSheet(item.setup);
    const { result } = await v2Drink(v2, item);
    const applied = result.operations.find(op => op.type === 'applyEffect')!;
    const effect = (applied as unknown as { effect: { name: string; duration: string; automation: Automation } }).effect;
    expect([effect.name, effect.duration]).toEqual(['Invincible', 'scene']);
    const converted = convertV1Automation({ actions: [{ id: 'x', label: 'X', steps: [{ op: 'effect',
      effect: v1Entry('consumables', 'doomsday-potion').automation!.actions![0].doomsday!.effect }] }] }, 'consumables', '/automation');
    const expected = (converted.rules[0].steps.find(step => step.type === 'applyEffect') as { effect: { automation: Automation } }).effect.automation;
    expect(effect.automation).toEqual(expected);
  });
});

/** Another campaign actor: a character with a saved sheet, or an NPC token (no owner, no sheet). */
interface Other { name: string; sheet?: CharacterSheet; owner?: string; connected?: boolean }

/** The host's copy of a party member (`LinkedActors.snapshot`), as the sheet receives it. */
function linked(c: CharacterSheet, id: string): LinkedActor {
  return { id, name: c.name, level: c.level, hp: { ...c.hp }, stress: { ...c.stress }, hope: { on: c.hope.on, slots: c.hope.slots },
    armorTrack: { ...c.armorTrack }, permanentHp: c.permanentHp ?? 0, lockedHp: 0,
    effects: c.effects.map(effect => ({ id: effect.id, key: (effect as { key?: string }).key || effect.name,
      ...effect.sourceKey !== undefined && { source: effect.sourceKey } })) };
}

/** The caster holding the live Life Ward card (or its v1 original), Hope 6. */
function wardCaster(live: boolean, hope = 6): CharacterSheet {
  const c = bare('Caster');
  c.hope.on = hope;
  place(c, 'card', live ? liveEntry('domain-cards', 'life-ward') : v1Entry('domain-cards', 'life-ward'));
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** Casts the live Life Ward as the Online Play sheet does: the campaign's actors and their host-linked copies. */
async function castWard(c: CharacterSheet, others: Record<string, Other>, target: string, offered: string[][] = []) {
  const copies: LinkedActors = new Map();
  applyLinkedActors(copies, { type: 'linkedActors', full: true, removed: [],
    actors: Object.entries(others).flatMap(([id, other]) => other.sheet ? [linked(other.sheet, id)] : []) });
  const actors = Object.entries(others).map(([id, other]) => ({ id, name: other.name, ownerId: other.owner ?? '' }));
  const online = new Set(Object.values(others).filter(other => other.connected).map(other => other.owner));
  const options = v2HostSheetOptions('self', () => undefined, () => actors as never, player => online.has(player), copies);
  const sources = sheetSources(c).sources;
  const ctx = { ...sheetContext(c, { sources, actors: options.v2Actors!(), party: options.v2Party!() }), createId: () => 'ward-1',
    interactions: { selectTargets: (request: { candidates: { id: string }[] }) => {
      offered.push(request.candidates.map(item => item.id));
      return request.candidates.some(item => item.id === target) ? [target] : [];
    } } };
  const source = v2Source(c, 'Life Ward');
  const rule = source.automation.rules.find(item => item.id === 'action-use')!;
  const before = structuredClone(ctx.state);
  return { ctx, source, rule, before, sources, result: await runRule(ctx, source, rule.id) };
}

describe('RD4 Life Ward (v1 lifeWard: the host\'s Life Ward branch of the feature action)', () => {
  const others = (): Record<string, Other> => ({
    ally: { name: 'Ally', sheet: bare('Ally'), owner: 'p1', connected: false },
    friend: { name: 'Friend', sheet: bare('Friend'), owner: 'p2', connected: true },
    goblin: { name: 'Goblin' },
  });

  it('offers another character, never the caster or an NPC token, spends 3 Hope and gives the target v1\'s ward', async () => {
    const offered: string[][] = [];
    const { result } = await castWard(wardCaster(true), others(), 'ally', offered);
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    // v1's host: another player's character (offline ones too), never the caster.
    expect(offered).toEqual([['ally', 'friend']]);
    expect(result.operations.filter(op => op.type === 'spend').map(op => op.amount)).toEqual([3]);
    const applied = result.operations.find(op => op.type === 'applyEffect')! as unknown as { holder: string;
      effect: { key: string; name: string; kind: string; duration: string; stacking: string; text: string; automation: Automation } };
    expect(applied.holder).toBe('ally');
    const v1Ward = (v1Entry('domain-cards', 'life-ward').automation!.actions![0].steps![0] as unknown as { effect: Record<string, unknown> }).effect;
    expect({ name: applied.effect.name, kind: applied.effect.kind, until: applied.effect.duration, text: applied.effect.text })
      .toEqual({ name: v1Ward.name, kind: v1Ward.kind, until: v1Ward.until, text: v1Ward.text });
    // v1's host removes the caster's other wards from every character first; the death resolution reads the declaration.
    expect(applied.effect.stacking).toBe('replaceSourceEverywhere');
    expect(applied.effect.automation.rules).toEqual([{ id: 'life-ward', trigger: { type: 'passive' },
      steps: [{ type: 'deathMove', kind: 'lifeWard', texts: expect.objectContaining({ consumed: expect.any(String) }) }] }]);
  });

  it('is blocked without 3 Hope, as v1\'s cost blocks it', async () => {
    const live = wardCaster(true, 2);
    const sources = sheetSources(live).sources;
    const source = v2Source(live, 'Life Ward');
    const { ruleBlocker } = await import('../automation-v2/surfaces');
    expect(await ruleBlocker(sheetContext(live, { sources }), source, source.automation.rules.find(rule => rule.id === 'action-use')!)).toBe('Not enough Hope');
  });
});

describe('RD4 conversion', () => {
  const convert = (automation: unknown, category: Category = 'items') => convertV1Automation(structuredClone(automation), category, '/automation');
  const rejects = (automation: unknown, path: string, category: Category = 'items') => {
    try { convert(automation, category); } catch (error) {
      expect(error).toBeInstanceOf(CatalogValidationError);
      expect((error as CatalogValidationError).diagnostics[0].path).toBe(path);
      return;
    }
    throw new Error(`converted: ${path}`);
  };

  it('rejects the host-written death state on an authored effect, and a ward outside a Life Ward source\'s targeted action', () => {
    for (const field of ['unconsciousHp', 'spectralHp', 'phaseMovement'])
      rejects({ actions: [{ id: 'a', label: 'A', steps: [{ op: 'effect', effect: { name: 'X', kind: 'buff', [field]: field === 'phaseMovement' ? true : 3 } }] }] },
        `/automation/actions/0/steps/0/effect/${field}`);
    rejects({ actions: [{ id: 'a', label: 'A', steps: [{ op: 'effect', effect: { name: 'Ward', kind: 'buff', lifeWard: true } }] }] },
      '/automation/actions/0/steps/0/effect/lifeWard');
    rejects({ deathMove: { kind: 'lifeWard' }, actions: [{ id: 'a', label: 'A', steps: [{ op: 'effect', effect: { name: 'Ward', kind: 'buff', lifeWard: true } }] }] },
      '/automation/actions/0/steps/0/effect/lifeWard', 'domain-cards');
    rejects({ deathMove: { kind: 'lifeWard' }, actions: [{ id: 'a', label: 'A', target: 'party', steps: [] }] }, '/automation/actions/0/target', 'domain-cards');
  });

  it('rejects what v1 ignores beside a death move', () => {
    rejects({ actions: [{ id: 'a', label: 'A', deathMove: 'risk', cost: { hope: 1 } }] }, '/automation/actions/0/cost');
    rejects({ actions: [{ id: 'a', label: 'A', deathMove: 'blaze' }] }, '/automation/actions/0/deathMove');
    rejects({ rollOptions: [{ id: 'a', label: 'A', roll: 'action', deathMove: 'risk' }] }, '/automation/rollOptions/0/deathMove');
    rejects({ deathMove: { kind: 'hopeBonus', moves: ['risk'], bonus: 1 }, uses: { max: 1, per: 'rest' } }, '/automation/deathMove/kind');
    rejects({ deathMove: { kind: 'egg' } }, '/automation/deathMove', 'weapons');
    rejects({ actions: [{ id: 'a', label: 'A', doomsday: { effect: { name: 'I', kind: 'buff' } }, steps: [{ op: 'gain', resource: 'hope', amount: 1 }] }] },
      '/automation/actions/0/steps', 'consumables');
    rejects({ deathMove: { kind: 'mask', moves: ['risk'], bonus: 1 }, resources: [{ id: 'death-mask', label: 'Tokens', initial: 0, max: 4 }],
      actions: [{ id: 'a', label: 'A', confirm: 'Sure?', steps: [{ op: 'gain', resource: 'death-mask', amount: 1 }] }] }, '/automation/actions/0/confirm');
  });
});

// The batches the runtime builds (as the sheet sends them), replayed by `AutomationBatchRD4Test` against the host on the start sheets.
describe('RD4 batches for the host (read by AutomationBatchRD4Test)', () => {
  const BATCHES = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/rd4-death-batches.json', import.meta.url));
  const start = (c: CharacterSheet) => structuredClone({ name: c.name, level: c.level, hp: c.hp, stress: c.stress, hope: c.hope,
    armorTrack: c.armorTrack, permanentHp: c.permanentHp, scars: c.scars, effects: c.effects, loadout: c.loadout, inventory: c.inventory,
    ...c.automationState && { automationState: c.automationState } });

  it('pins the batches of the runtime, matching v1', async () => {
    const scenarios: unknown[] = [];
    for (const item of [CASES[0], CASES[1], CASES[4]]) {
      const c = doomSheet(item.setup);
      const run = await v2Drink(c, item);
      const request = buildBatch(run.before, run.result, { actor: run.ctx.actor, actors: { [run.ctx.actor]: 'ACTOR' }, source: run.source,
        sources: run.sources, rule: run.rule.id });
      // The expected sheet was v1's (task RD4); the pinned file keeps those values, which the v2 run must still reach.
      const sheet = after(run.result);
      scenarios.push({ name: `Doomsday Potion: ${item.name}`, start: { ACTOR: start(c) }, request,
        expected: { ACTOR: { hp: sheet.hp, stress: sheet.stress, scars: sheet.scars, hope: sheet.hope, hopeSlots: sheet.slots,
          effects: sheet.effects, qty: 1 } } });
    }
    const caster = wardCaster(true);
    const held = bare('Friend');
    held.effects = [{ id: 'old-ward', name: 'Life Ward', key: 'Life Ward', kind: 'buff', until: 'manual', stacking: 'replaceSourceEverywhere',
      source: 'Life Ward', sourceKey: v2Source(caster, 'Life Ward').key, sourceActorId: 'ACTOR', params: {},
      automation: { rules: [{ id: 'life-ward', trigger: { type: 'passive' }, steps: [{ type: 'deathMove', kind: 'lifeWard' }] }] } } as never];
    const ally = bare('Ally');
    const ward = await castWard(caster, { ally: { name: 'Ally', sheet: ally, owner: 'p1' }, friend: { name: 'Friend', sheet: held, owner: 'p2' } }, 'ally');
    if (ward.result.status !== 'completed') throw new Error(JSON.stringify(ward.result));
    const request = buildBatch(ward.before, ward.result, { actor: 'self', actors: { self: 'ACTOR', ally: 'ALLY', friend: 'FRIEND' },
      source: ward.source, sources: ward.sources, rule: ward.rule.id });
    scenarios.push({ name: 'Life Ward on an offline ally moves the caster\'s ward', start: { ACTOR: start(caster), ALLY: start(ally), FRIEND: start(held) },
      request, expected: { ACTOR: { hope: 3 }, ALLY: { effects: ['Life Ward'] }, FRIEND: { effects: [] } } });
    if (process.env.UPDATE_RD4_FIXTURE) writeFileSync(BATCHES, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(BATCHES, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});

describe('RD4 Life Ward borrowed by Copycat (the generic borrowed-card path, task J3)', () => {
  it('keeps its targeted action, the ward\'s declaration and stacking, and validates as a card', async () => {
    const { prepareBorrowedCard } = await import('./copycat');
    const { validateCatalog } = await import('../automation-v2/validate');
    const borrowed = prepareBorrowedCard(liveEntry('domain-cards', 'life-ward') as never);
    const automation = borrowed.automation as unknown as Automation;
    expect(() => validateCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'domain-cards', label: 'Fixture',
      entries: [{ id: 'copied', name: 'Life Ward', automation }] })).not.toThrow();
    const rule = automation.rules.find(item => item.id === 'action-use')!;
    expect(rule.steps.map(step => step.type)).toEqual(['spend', 'selectTargets', 'forEach']);
    const ward = JSON.stringify(rule);
    expect(ward).toContain('"stacking":"replaceSourceEverywhere"');
    expect(ward).toContain('{"type":"deathMove","kind":"lifeWard","texts":{');
  });
});
