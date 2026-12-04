// Death moves as automation. The death resolution stays code-owned (`death.ts`, `death-view.ts`, the host's `DeathMoves`); the sources
// configure it with a `deathMove` declaration, a death-move action opens the core dialog, the Doomsday Potion runs on primitives and
// Life Ward gives a ward effect that declares `deathMove {kind: "lifeWard"}`. The results are pinned as literals and snapshots.
// The batches are pinned in `rd4-death-batches.json`, which `AutomationBatchRD4Test` replays against the host.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalogText } from '../test-support/catalog-fixtures';
import { buildBatch } from './automation/batch';
import { sheetContext, sheetSources } from './automation/dispatch';
import type { ActorSnapshot } from '../automation/evaluate';
import { runRule, type RuntimeSource } from '../automation/runtime';
import type { Automation } from '../automation/schema';
import { actionReport } from './automation/surfaces';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { syncAutomationState } from './automation-state';
import { cardFrom, type CompendiumEntry } from './compendium';
import { mockCharacter, type CharacterSheet } from './data';
import { syncDeathState } from './death';
import FIXTURES from '../test-support/fixtures/daggerheart/death-moves.json';
import { applyLinkedActors, hostSheetOptions, type LinkedActors } from './online-sheet-options';
import { deathMoveStep } from './sheet/sheet-actions';
import { renderSheetView, SheetBus } from './view';
import type { LinkedActor } from '../protocol';

type Entry = CompendiumEntry & { id: string; name: string; automation?: Automation;
  features?: Array<{ name: string; text?: string; automation?: Automation }> };
const liveEntry = (file: string, id: string): Entry => (JSON.parse(liveCatalogText(file)).entries as Entry[]).find(item => item.id === id)!;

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

/** The live entries with a death-move action, where the sheet holds them, and their button text. */
const DEATH_ACTIONS: Array<{ file: string; id: string; slot: Slot; feature?: string; button: string; move: string; uses?: boolean }> = [
  { file: 'armor', id: 'hallowed-heroplate', slot: 'armor', button: 'Blessed', move: 'risk', uses: true },
  { file: 'domain-cards', id: 'battle-hardened', slot: 'card', button: 'Instead of death move: clear HP', move: 'battleHardened', uses: true },
  { file: 'domain-cards', id: 'unbreakable', slot: 'card', button: 'At last HP: clear HP', move: 'unbreakable' },
  { file: 'consumables', id: 'cathartoid-egg', slot: 'consumable', button: 'Break egg (death move)', move: 'egg' },
  { file: 'classes', id: 'blood-hunter-order-of-the-ghost-slayer-mastery', slot: 'feature', feature: 'Spectral Form', button: 'Death move', move: 'spectral' },
];

/** The death-state cases the action's blocker reads, and a spent use (the source counter). */
const STATES: Array<{ name: string; apply: (c: CharacterSheet) => void; spent?: boolean }> = [
  { name: 'every HP marked', apply: c => { c.hp.on = 6; } },
  { name: 'an HP unmarked', apply: c => { c.hp.on = 5; } },
  { name: 'every HP permanently marked', apply: c => { c.hp.on = 6; c.permanentHp = 6; } },
  { name: 'a pending Risk It All recovery', apply: c => { c.hp.on = 6; c.pendingDeathRoll = { id: 1, ts: 2 }; } },
  { name: 'the source\'s use spent', apply: c => { c.hp.on = 6; }, spent: true },
];

describe('death-move actions (v1 routeDeathAction)', () => {
  function sheet(item: typeof DEATH_ACTIONS[number], state: typeof STATES[number]): CharacterSheet {
    const c = bare();
    place(c, item.slot, liveEntry(item.file, item.id), item.feature);
    state.apply(c);
    expect(syncAutomationState(c)).toBeUndefined();
    if (state.spent && item.uses) {
      const source = sheetSources(c).sources.find(item => item.automation.rules.some(rule => deathMoveStep(rule)))!;
      c.automationState ??= { version: 1, sources: {} };
      c.automationState.sources[source.key] = { source: { kind: item.slot === 'armor' ? 'armor' : 'card', name: source.name },
        counters: { source: { used: 1, per: 'longRest' } } };
    }
    return c;
  }

  async function press(c: CharacterSheet, text: string) {
    const { body } = installFakeDom();
    const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onCommit: async () => true,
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
      // The result is pinned as a snapshot.
      const v2 = await press(sheet(item, state), item.button);
      expect(v2).toMatchSnapshot();
      expect(v2.disabled).toBe(state.name !== 'every HP marked');
      if (!v2.disabled) expect(v2.chosen).toBe(item.move);
    });
});

describe('death-move declarations', () => {
  it('keeps the Mask token gain\'s table confirmation and its capped pool', async () => {
    const live = bare();
    place(live, 'item', liveEntry('items', 'mask-of-the-dance-master'));
    expect(syncAutomationState(live)).toBeUndefined();
    const rule = v2Source(live, 'Mask of the Dance Master').automation.rules.find(item => item.id === 'action-gain-token')!;
    expect(rule.presentation?.confirm).toBe('Confirm at the table that you have earned this Mask token.');
    // One token, capped at its pool's max of 4.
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

  /** The drinker's state after a drink. */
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

describe('Doomsday Potion (v1 rollDoomsday)', () => {
  // The lines and sheet are pinned as a snapshot (and three cases' sheets in rd4-death-batches.json, below).
  it.each(CASES.map(item => [item.name, item] as const))('%s: the same sheet and report lines as v1', async (_name, item) => {
    const v2 = doomSheet(item.setup);
    const { result, lines } = await v2Drink(v2, item);
    expect(lines.length).toBeGreaterThan(0);
    expect({ lines, sheet: after(result) }).toMatchSnapshot();
    // The run uses up one potion in the same commit.
    expect(result.operations.filter(op => op.type === 'consumeItem')).toHaveLength(1);
  });

  it('applies the Invincible effect: doubled Proficiency and immunity to all damage until the end of the scene', async () => {
    const item = CASES[0];
    const v2 = doomSheet(item.setup);
    const { result } = await v2Drink(v2, item);
    const applied = result.operations.find(op => op.type === 'applyEffect')!;
    const effect = (applied as unknown as { effect: { name: string; duration: string; automation: Automation } }).effect;
    expect([effect.name, effect.duration]).toEqual(['Invincible', 'scene']);
    expect(effect.automation).toEqual(FIXTURES.invincibleAutomation);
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

/** The caster holding the live Life Ward card, Hope 6. */
function wardCaster(hope = 6): CharacterSheet {
  const c = bare('Caster');
  c.hope.on = hope;
  place(c, 'card', liveEntry('domain-cards', 'life-ward'));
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
  const options = hostSheetOptions('self', () => undefined, () => actors as never, player => online.has(player), copies);
  const sources = sheetSources(c).sources;
  const ctx = { ...sheetContext(c, { sources, actors: options.partyActors!(), party: options.partyMembers!() }), createId: () => 'ward-1',
    interactions: { selectTargets: (request: { candidates: { id: string }[] }) => {
      offered.push(request.candidates.map(item => item.id));
      return request.candidates.some(item => item.id === target) ? [target] : [];
    } } };
  const source = v2Source(c, 'Life Ward');
  const rule = source.automation.rules.find(item => item.id === 'action-use')!;
  const before = structuredClone(ctx.state);
  return { ctx, source, rule, before, sources, result: await runRule(ctx, source, rule.id) };
}

describe('Life Ward', () => {
  const others = (): Record<string, Other> => ({
    ally: { name: 'Ally', sheet: bare('Ally'), owner: 'p1', connected: false },
    friend: { name: 'Friend', sheet: bare('Friend'), owner: 'p2', connected: true },
    goblin: { name: 'Goblin' },
  });

  it('offers another character, never the caster or an NPC token, spends 3 Hope and gives the target the ward', async () => {
    const offered: string[][] = [];
    const { result } = await castWard(wardCaster(), others(), 'ally', offered);
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    // Another player's character (offline ones too), never the caster.
    expect(offered).toEqual([['ally', 'friend']]);
    expect(result.operations.filter(op => op.type === 'spend').map(op => op.amount)).toEqual([3]);
    const applied = result.operations.find(op => op.type === 'applyEffect')! as unknown as { holder: string;
      effect: { key: string; name: string; kind: string; duration: string; stacking: string; text: string; automation: Automation } };
    expect(applied.holder).toBe('ally');
    expect({ name: applied.effect.name, kind: applied.effect.kind, until: applied.effect.duration, text: applied.effect.text })
      .toEqual({ name: 'Life Ward', kind: 'buff', until: 'manual', text: 'Clear 1 HP instead of making a death move. Ends when used, '
        + 'when the caster recasts Life Ward, or on the caster\'s long rest (not the target\'s).' });
    // The caster's other wards are removed from every character first; the death resolution reads the declaration.
    expect(applied.effect.stacking).toBe('replaceSourceEverywhere');
    expect(applied.effect.automation.rules).toEqual([{ id: 'life-ward', trigger: { type: 'passive' },
      steps: [{ type: 'deathMove', kind: 'lifeWard', texts: expect.objectContaining({ consumed: expect.any(String) }) }] }]);
  });

  it('is blocked without 3 Hope, by its cost', async () => {
    const live = wardCaster(2);
    const sources = sheetSources(live).sources;
    const source = v2Source(live, 'Life Ward');
    const { ruleBlocker } = await import('./automation/surfaces');
    expect(await ruleBlocker(sheetContext(live, { sources }), source, source.automation.rules.find(rule => rule.id === 'action-use')!)).toBe('Not enough Hope');
  });
});

// The batches the runtime builds (as the sheet sends them), replayed by `AutomationBatchRD4Test` against the host on the start sheets.
describe('batches for the host (read by AutomationBatchRD4Test)', () => {
  const BATCHES = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/rd4-death-batches.json', import.meta.url));
  const start = (c: CharacterSheet) => structuredClone({ name: c.name, level: c.level, hp: c.hp, stress: c.stress, hope: c.hope,
    armorTrack: c.armorTrack, permanentHp: c.permanentHp, scars: c.scars, effects: c.effects, loadout: c.loadout, inventory: c.inventory,
    ...c.automationState && { automationState: c.automationState } });

  it('pins the batches of the runtime', async () => {
    const scenarios: unknown[] = [];
    for (const item of [CASES[0], CASES[1], CASES[4]]) {
      const c = doomSheet(item.setup);
      const run = await v2Drink(c, item);
      const request = buildBatch(run.before, run.result, { actor: run.ctx.actor, actors: { [run.ctx.actor]: 'ACTOR' }, source: run.source,
        sources: run.sources, rule: run.rule.id });
      // The pinned file keeps the expected sheet, which the run must reach.
      const sheet = after(run.result);
      scenarios.push({ name: `Doomsday Potion: ${item.name}`, start: { ACTOR: start(c) }, request,
        expected: { ACTOR: { hp: sheet.hp, stress: sheet.stress, scars: sheet.scars, hope: sheet.hope, hopeSlots: sheet.slots,
          effects: sheet.effects, qty: 1 } } });
    }
    const caster = wardCaster();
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
    if (process.env.UPDATE_DEATH_MOVES_FIXTURE) writeFileSync(BATCHES, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(BATCHES, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});

describe('Life Ward borrowed by Copycat (the generic borrowed-card path)', () => {
  it('keeps its targeted action, the ward\'s declaration and stacking, and validates as a card', async () => {
    const { prepareBorrowedCard } = await import('./copycat');
    const { validateCatalog } = await import('../automation/validate');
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
