// Death moves as automation. The death resolution stays code-owned (`death.ts`, `death-view.ts`, the host's `DeathMoves`); the sources
// configure it with a `deathMove` declaration, a death-move action opens the core dialog, a potion runs on primitives (rolls, the scars
// core track, an HP clear held by the healing floor, an effect, the potion used up) and a ward card gives a ward effect that declares
// `deathMove {kind: "lifeWard"}`. The sources are test catalog entries; the dialog states and the potion's results are pinned as snapshots.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { testEntry } from '../test-support/test-catalogs';
import { buildBatch } from './automation/batch';
import { sheetContext, sheetSources } from './automation/dispatch';
import type { ActorSnapshot } from '../automation/evaluate';
import { runRule, type RuntimeSource, dieByDie } from '../automation/runtime';
import type { Automation } from '../automation/schema';
import { actionReport } from './automation/surfaces';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { chosenLabels, findChoice } from '../test-support/choice';
import { syncAutomationState } from './automation-state';
import { cardFrom, type CompendiumEntry } from './compendium';
import { mockCharacter, type CharacterSheet } from './data';
import { syncDeathState } from './death';
import { applyLinkedActors, hostSheetOptions, type LinkedActors } from './online-sheet-options';
import { deathMoveStep } from './sheet/sheet-actions';
import { sharedText } from './text-catalog';
import { renderSheetView, SheetBus } from './view';
import type { LinkedActor } from '../protocol';

type Entry = CompendiumEntry & { id: string; name: string; automation?: Automation };
type Step = { type: string; move?: string; amount?: number; max?: number; pool?: string; effect?: Record<string, unknown>; steps?: Step[];
  then?: Step[]; else?: Step[] };
const rulesOf = (entry: Entry) => (entry.automation as unknown as { rules: Array<{ id: string; texts?: Record<string, string>; steps: Step[] }> }).rules;
const allSteps = (steps: Step[]): Step[] => steps.flatMap(step => [step, ...allSteps([...step.steps ?? [], ...step.then ?? [], ...step.else ?? []])]);

const DEATH_CARD = testEntry<Entry>('domain-cards', 'test-death-move-card');
const TOKEN_ITEM = testEntry<Entry>('items', 'test-death-token-item');
const POTION = testEntry<Entry>('consumables', 'test-doom-roll-potion');
const WARD_CARD = testEntry<Entry>('domain-cards', 'test-ward-card');
const WARD_RULE = rulesOf(WARD_CARD).find(rule => rule.id === 'action-use')!;
const WARD_EFFECT = allSteps(WARD_RULE.steps).find(step => step.type === 'applyEffect')!.effect as {
  key: string; name: string; kind: string; duration: string; stacking: string; text: string; automation: Automation };
const WARD_COST = WARD_RULE.steps.find(step => step.type === 'spend')!.amount!;

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

function bare(name = 'Aria'): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.activeArmor = undefined; c.name = name; c.level = 3;
  c.hp.on = 0; c.hp.slots = 6; c.stress.on = 0; c.stress.slots = 6; c.hope.on = 2; c.hope.slots = 6; c.hope.total = 6;
  c.armorTrack.on = 0; c.armorTrack.slots = 3; c.scars = 0; c.permanentHp = 0;
  return c;
}

function v2Source(c: CharacterSheet, name: string): RuntimeSource {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  const source = sources.find(item => item.name === name);
  expect(source, name).toBeTruthy();
  return source!;
}

/** The death-state cases the action's blocker reads, and a spent use (the source counter). */
const STATES: Array<{ name: string; apply: (c: CharacterSheet) => void; spent?: boolean }> = [
  { name: 'every HP marked', apply: c => { c.hp.on = 6; } },
  { name: 'an HP unmarked', apply: c => { c.hp.on = 5; } },
  { name: 'every HP permanently marked', apply: c => { c.hp.on = 6; c.permanentHp = 6; } },
  { name: 'a pending Risk It All recovery', apply: c => { c.hp.on = 6; c.pendingDeathRoll = { id: 1, ts: 2 }; } },
  { name: 'the source\'s use spent', apply: c => { c.hp.on = 6; }, spent: true },
];

describe('death-move actions', () => {
  const action = rulesOf(DEATH_CARD).find(rule => rule.id === 'action-use')!;
  const move = action.steps.find(step => step.type === 'deathMove')!.move!;

  function sheet(state: typeof STATES[number]): CharacterSheet {
    const c = bare();
    c.loadout.push(cardFrom(structuredClone(DEATH_CARD), c));
    state.apply(c);
    expect(syncAutomationState(c)).toBeUndefined();
    if (state.spent) {
      const source = sheetSources(c).sources.find(item => item.automation.rules.some(rule => deathMoveStep(rule)))!;
      c.automationState ??= { version: 1, sources: {} };
      c.automationState.sources[source.key] = { source: { kind: 'card', name: source.name }, counters: { source: { used: 1, per: 'longRest' } } };
    }
    return c;
  }

  async function press(c: CharacterSheet) {
    const { body } = installFakeDom();
    const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onCommit: async () => true,
      onDeathMove: async () => undefined, onDeathOptions: async () => ({ undying: false, bonuses: [], options: ['blaze', 'avoid', 'risk',
        'spectral', 'egg', 'battleHardened', 'unbreakable'].map(item => ({ move: item, label: item })) }) }) as unknown as FakeElement;
    await settle();
    await root.querySelectorAll('button').find(item => item.text() === sharedText('sheet.tab.cards'))!.click();
    await settle();
    // The button shows the action's label (with its cost, if any).
    const button = root.querySelectorAll('button').find(item => item.text().includes(action.texts!.button));
    expect(button).toBeTruthy();
    const view = { disabled: button!.disabled, title: button!.title, chosen: undefined as string | undefined };
    if (!button!.disabled) {
      await button!.click();
      await settle();
      const dialog = body.querySelectorAll('dialog').find(item => item.ariaLabel === sharedText('death.dialog.ariaLabel'));
      view.chosen = dialog && chosenLabels(findChoice(dialog, sharedText('death.dialog.ariaLabel'))!)[0];
    }
    return view;
  }

  it.each(STATES.map(state => [state.name, state] as const))('with %s: the button, its blocker and the dialog\'s move', async (_name, state) => {
    const view = await press(sheet(state));
    expect(view).toMatchSnapshot();
    expect(view.disabled).toBe(state.name !== 'every HP marked');
    if (!view.disabled) expect(view.chosen).toBe(move);
  });
});

describe('death-move declarations', () => {
  it('keeps a token gain\'s table confirmation and its capped pool', async () => {
    const c = bare();
    c.inventory.push({ name: TOKEN_ITEM.name, note: '', type: 'gear', qty: 1, automation: structuredClone(TOKEN_ITEM.automation) });
    expect(syncAutomationState(c)).toBeUndefined();
    const declared = rulesOf(TOKEN_ITEM).find(item => item.id === 'action-gain-token')! as unknown as { presentation: { confirm: string } };
    const resource = allSteps(rulesOf(TOKEN_ITEM).flatMap(rule => rule.steps)).find(step => step.type === 'resource')!;
    const rule = v2Source(c, TOKEN_ITEM.name).automation.rules.find(item => item.id === 'action-gain-token')!;
    expect(rule.presentation?.confirm).toBe(declared.presentation.confirm);
    // One token, capped at its pool's max.
    for (const [tokens, after] of [[0, 1], [resource.max! - 1, resource.max!], [resource.max!, resource.max!]]) {
      c.resources = { [resource.pool!]: tokens };
      const sources = sheetSources(c).sources;
      const result = await runRule(sheetContext(c, { sources }), v2Source(c, TOKEN_ITEM.name), rule.id);
      if (result.status !== 'completed') throw new Error(JSON.stringify(result));
      expect(result.state.pools?.[resource.pool!]).toBe(after);
    }
  });
});

/** A potion case: the sheet before, and per Hope slot its first d12 and (when marked) its second. */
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

function potionSheet(setup: (c: CharacterSheet) => void): CharacterSheet {
  const c = bare();
  setup(c);
  syncDeathState(c);
  c.inventory.push({ name: POTION.name, note: '', type: 'consumable', qty: 2, capped: true, automation: structuredClone(POTION.automation) });
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** The drinker's state after a drink. */
function after(result: Awaited<ReturnType<typeof drink>>['result']) {
  const actor = result.state.actors[Object.keys(result.state.actors)[0]] as ActorSnapshot;
  return { hp: actor.tracks.hp.marked, stress: actor.tracks.stress.marked, scars: actor.tracks.scars!.marked,
    hope: actor.tracks.hope.current, slots: actor.tracks.hope.max, effects: actor.effects.map(effect => effect.key) };
}

async function drink(c: CharacterSheet, item: Case) {
  const slots = c.hope.slots;
  const faces = [...Array.from({ length: slots }, (_, i) => item.first[i] ?? 1), ...Array.from({ length: slots }, (_, i) => item.second[i] ?? 1)];
  const sources = sheetSources(c).sources;
  const source = v2Source(c, POTION.name);
  const ctx = { ...sheetContext(c, { sources }), rollDice: dieByDie(() => faces.shift() ?? 1), createId: () => 'potion-effect' };
  const before = structuredClone(ctx.state);
  const rule = source.automation.rules.find(item => item.id === 'action-drink')!;
  const result = await runRule(ctx, source, rule.id);
  if (result.status !== 'completed') throw new Error(JSON.stringify(result));
  return { ctx, source, rule, result, before, sources, lines: actionReport(ctx, source, rule, result, { actor: c.name }).lines };
}

describe('a death potion on primitives', () => {
  // The lines and sheet are pinned as a snapshot.
  it.each(CASES.map(item => [item.name, item] as const))('%s: the sheet and report lines', async (_name, item) => {
    const c = potionSheet(item.setup);
    const { result, lines } = await drink(c, item);
    expect(lines.length).toBeGreaterThan(0);
    expect({ lines, sheet: after(result) }).toMatchSnapshot();
    // The run uses up one potion in the same commit.
    expect(result.operations.filter(op => op.type === 'consumeItem')).toHaveLength(1);
  });

  it('applies the effect the potion declares', async () => {
    const item = CASES[0];
    const { result } = await drink(potionSheet(item.setup), item);
    const applied = result.operations.find(op => op.type === 'applyEffect')!;
    const declared = allSteps(rulesOf(POTION).flatMap(rule => rule.steps)).find(step => step.type === 'applyEffect')!.effect!;
    const effect = (applied as unknown as { effect: { name: string; duration: string; automation: Automation } }).effect;
    expect([effect.name, effect.duration]).toEqual([declared.name, declared.duration]);
    expect(effect.automation).toEqual(declared.automation);
  });

  it('builds the batch the host applies: the tracks, the effect and the used potion', async () => {
    const item = CASES[0];
    const run = await drink(potionSheet(item.setup), item);
    const request = buildBatch(run.before, run.result, { actor: run.ctx.actor, actors: { [run.ctx.actor]: 'ACTOR' }, source: run.source,
      sources: run.sources, rule: run.rule.id });
    expect(request.operations.map(op => op.type)).toEqual(expect.arrayContaining(['change', 'applyEffect', 'consumeItem']));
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

/** The caster holding the ward card, Hope 6. */
function wardCaster(hope = 6): CharacterSheet {
  const c = bare('Caster');
  c.hope.on = hope;
  c.loadout.push(cardFrom(structuredClone(WARD_CARD), c));
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** Casts the ward as the Online Play sheet does: the campaign's actors and their host-linked copies. */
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
  const source = v2Source(c, WARD_CARD.name);
  const rule = source.automation.rules.find(item => item.id === 'action-use')!;
  const before = structuredClone(ctx.state);
  return { ctx, source, rule, before, sources, result: await runRule(ctx, source, rule.id) };
}

describe('a ward card (a lifeWard declaration on another character)', () => {
  const others = (): Record<string, Other> => ({
    ally: { name: 'Ally', sheet: bare('Ally'), owner: 'p1', connected: false },
    friend: { name: 'Friend', sheet: bare('Friend'), owner: 'p2', connected: true },
    goblin: { name: 'Goblin' },
  });

  it('offers another character, never the caster or an NPC token, spends its Hope and gives the target the ward', async () => {
    const offered: string[][] = [];
    const { result } = await castWard(wardCaster(), others(), 'ally', offered);
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    // Another player's character (offline ones too), never the caster.
    expect(offered).toEqual([['ally', 'friend']]);
    expect(result.operations.filter(op => op.type === 'spend').map(op => op.amount)).toEqual([WARD_COST]);
    const applied = result.operations.find(op => op.type === 'applyEffect')! as unknown as { holder: string; effect: typeof WARD_EFFECT };
    expect(applied.holder).toBe('ally');
    expect({ name: applied.effect.name, kind: applied.effect.kind, until: applied.effect.duration, text: applied.effect.text })
      .toEqual({ name: WARD_EFFECT.name, kind: WARD_EFFECT.kind, until: WARD_EFFECT.duration, text: WARD_EFFECT.text });
    // The caster's other wards are removed from every character first; the death resolution reads the declaration.
    expect(applied.effect.stacking).toBe('replaceSourceEverywhere');
    expect(applied.effect.automation).toEqual(WARD_EFFECT.automation);
    expect(JSON.stringify(applied.effect.automation)).toContain('{"type":"deathMove","kind":"lifeWard"');
  });

  it('is blocked without its Hope, by its cost', async () => {
    const c = wardCaster(WARD_COST - 1);
    const sources = sheetSources(c).sources;
    const source = v2Source(c, WARD_CARD.name);
    const { ruleBlocker } = await import('./automation/surfaces');
    expect(await ruleBlocker(sheetContext(c, { sources }), source, source.automation.rules.find(rule => rule.id === 'action-use')!))
      .toBe(sharedText('blocked.notEnoughHope'));
  });

  it('builds the batch the host applies: the Hope, the new ward on the ally and the old ward moved off another character', async () => {
    const caster = wardCaster();
    const held = bare('Friend');
    held.effects = [{ id: 'old-ward', name: WARD_EFFECT.name, key: WARD_EFFECT.key, kind: 'buff', until: 'manual', stacking: 'replaceSourceEverywhere',
      source: WARD_CARD.name, sourceKey: v2Source(caster, WARD_CARD.name).key, sourceActorId: 'ACTOR', params: {},
      automation: { rules: [{ id: 'test-ward', trigger: { type: 'passive' }, steps: [{ type: 'deathMove', kind: 'lifeWard' }] }] } } as never];
    const ward = await castWard(caster, { ally: { name: 'Ally', sheet: bare('Ally'), owner: 'p1' }, friend: { name: 'Friend', sheet: held, owner: 'p2' } }, 'ally');
    if (ward.result.status !== 'completed') throw new Error(JSON.stringify(ward.result));
    const request = buildBatch(ward.before, ward.result, { actor: 'self', actors: { self: 'ACTOR', ally: 'ALLY', friend: 'FRIEND' },
      source: ward.source, sources: ward.sources, rule: ward.rule.id });
    const ops = request.operations as unknown as Array<{ type: string; amount?: number; holder?: string }>;
    expect(ops.filter(op => op.type === 'spend').map(op => op.amount)).toEqual([WARD_COST]);
    expect(ops.filter(op => op.type === 'applyEffect').map(op => op.holder)).toEqual(['ALLY']);
  });
});

describe('a ward card borrowed by Copycat (the generic borrowed-card path)', () => {
  it('keeps its targeted action, the ward\'s declaration and stacking, and validates as a card', async () => {
    const { prepareBorrowedCard } = await import('./copycat');
    const { validateCatalog } = await import('../automation/validate');
    const borrowed = prepareBorrowedCard(structuredClone(WARD_CARD) as never);
    const automation = borrowed.automation as unknown as Automation;
    expect(() => validateCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'domain-cards', label: 'Fixture',
      entries: [{ id: 'copied', name: WARD_CARD.name, automation }] })).not.toThrow();
    const rule = automation.rules.find(item => item.id === 'action-use')!;
    expect(rule.steps.map(step => step.type)).toEqual(WARD_RULE.steps.map(step => step.type));
    const ward = JSON.stringify(rule);
    expect(ward).toContain('"stacking":"replaceSourceEverywhere"');
    expect(ward).toContain('{"type":"deathMove","kind":"lifeWard","texts":{');
  });
});
