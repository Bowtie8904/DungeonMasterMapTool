// Consumables and tokens: the portions of a test jar and the layer roll of a test aura card run through the runtime and the
// host's commit (`AutomationBatch.apply`, mirrored in `commit` below). The entries are the test catalog's test-portion-jar and
// test-layer-aura-card; the batches they produce are pinned in a fixture `OnlineServerAutomationBatchTest` replays against the host.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet, type InventoryItem } from '../daggerheart/data';
import { syncResources, type ActiveEffect } from '../daggerheart/engine';
import { buildBatch } from '../daggerheart/automation/batch';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { settleEffects } from '../daggerheart/automation/lifecycle';
import { runRule, type Operation, type RuntimeSource, dieByDie } from './runtime';
import type { Automation, Effect, Step } from './schema';
import { sharedText } from '../daggerheart/text-catalog';
import { testEntry } from '../test-support/test-catalogs';

type Entry = { id: string; name: string; automation: Automation };
const ENTRIES = { jar: testEntry<Entry>('consumables', 'test-portion-jar'), aura: testEntry<Entry>('domain-cards', 'test-layer-aura-card') };
/** The aura card's effect, as its activation applies it. */
const AURA_EFFECT = 'Test Layer Aura';
/** The layer roll's report lines, read from the card. */
const LAYER_REPORTS = (() => {
  const branch = ENTRIES.aura.automation.rules.find(item => item.id === 'action-defend')!.steps.find(step => step.type === 'branch') as Extract<Step, { type: 'branch' }>;
  const text = (steps: Step[] | undefined) => (steps!.find(step => step.type === 'report') as Extract<Step, { type: 'report' }>).text;
  return { saved: (remaining: number) => text(branch.then).replace('{remaining}', String(remaining)), ended: text(branch.else) };
})();
const automation = (entry: Entry): Automation => structuredClone(entry.automation);
const rule = (automation: Automation, id: string) => automation.rules.find(item => item.id === id)!;

function sheet(): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.hp.on = 0; c.stress.on = 0; c.hope.on = 4; c.armorTrack.on = 0; c.scars = 0; c.permanentHp = 0;
  return c;
}

function source(c: CharacterSheet, name: string): RuntimeSource {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  return sources.find(item => item.name === name)!;
}

/** Applies a completed run to the sheet the way the host's batch commit stores it (`AutomationBatch.apply`). */
function commit(c: CharacterSheet, operations: readonly Operation[], pools: Record<string, number> | undefined): void {
  c.resources = { ...c.resources, ...pools };
  for (const op of operations) if (op.type === 'consumeItem') {
    const item = c.inventory.find(row => row.instanceId === op.source)!;
    // An emptied stack leaves the sheet, as in the host's batch.
    item.qty -= Number(op.amount);
    if (item.qty <= 0) c.inventory = c.inventory.filter(row => row !== item);
  }
  expect(syncAutomationState(c)).toBeUndefined();
}

async function run(c: CharacterSheet, name: string, rule: string, rollDie?: () => number) {
  const ctx = { ...sheetContext(c, { sources: sheetSources(c).sources, ...rollDie && { rollDice: dieByDie(rollDie) }, interactions: { requestDamage: async () => true } }) };
  const result = await runRule(ctx, source(c, name), rule);
  if (result.status !== 'completed') throw new Error(JSON.stringify(result));
  commit(c, result.operations, result.state.pools);
  return result;
}

describe('portions', () => {
  const jam = ENTRIES.jar;

  function carry(c: CharacterSheet, qty: number): InventoryItem {
    const row: InventoryItem = { name: jam.name, type: 'consumable', qty, automation: automation(jam) };
    c.inventory.push(row);
    syncResources(c);
    expect(syncAutomationState(c)).toBeUndefined();
    return row;
  }

  // A pool nobody wrote yet holds the initial value its resource declares.
  const state = (c: CharacterSheet) => ({ qty: c.inventory[0]?.qty ?? 0, pool: c.resources!['test-portions'] ?? 5 });

  it.each([[2], [1]])('eats every portion and throws the jar with %i jars', async qty => {
    const c2 = sheet();
    carry(c2, qty);
    const out: unknown[] = [state(c2)];
    for (const id of ['eat', 'eat', 'eat', 'eat', 'eat', 'throw', 'eat', 'throw']) {
      if (!c2.inventory.length) break;
      await run(c2, jam.name, `action-${id}`);
      out.push({ id, ...state(c2) });
    }
    // Each eat spends a portion; the last one uses the jar up and refills the pool for the next jar.
    const eats = [4, 3, 2, 1].map(pool => ({ id: 'eat', qty, pool }));
    expect(out).toEqual([{ qty, pool: 5 }, ...eats, { id: 'eat', qty: qty - 1, pool: 5 }, ...qty > 1 ? [{ id: 'throw', qty: 0, pool: 5 }] : []]);
  });

  it('keeps a stack of jars at the same portion count across the refill and removes the last jar', async () => {
    const c2 = sheet();
    carry(c2, 2);
    for (let i = 0; i < 5; i++) await run(c2, jam.name, 'action-eat');
    expect(state(c2)).toEqual({ qty: 1, pool: 5 });
    await run(c2, jam.name, 'action-throw');
    expect(state(c2).qty).toBe(0);
    expect(c2.resources!['test-portions'] ?? 5).toBe(5);
  });
});

describe('layer roll', () => {
  const aura = ENTRIES.aura;
  const auraAutomation = automation(aura);
  const actionRule = rule(auraAutomation, 'action-defend');

  function carry(layers: number): CharacterSheet {
    const c = sheet();
    c.features.push({ source: 'Class', name: aura.name, text: '', automation: auraAutomation });
    c.resources = { 'test-layers': layers };
    // The effect the activation trigger applies, as the host stores an applied effect.
    const applied = rule(auraAutomation, 'trigger-activate').steps.find(step => step.type === 'applyEffect') as Extract<Step, { type: 'applyEffect' }>;
    const { duration, ...definition } = applied.effect as Effect;
    c.effects.push({ ...definition, id: 'aura-1', until: duration, source: aura.name, sourceKey: 'aura', sourceActorId: 'self', params: {} } as unknown as ActiveEffect);
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  it('rolls the layers with a roll step, clears one layer or all of them and reports', () => {
    expect(actionRule.steps.map(step => step.type)).toEqual(['require', 'require', 'roll', 'forEach', 'branch']);
    expect(actionRule.steps[2]).toMatchObject({ type: 'roll', dice: { count: { expr: 'resources["test-layers"]' }, sides: 6 }, as: 'layerRoll' });
    expect(actionRule.presentation?.noReport).toBeUndefined();
    expect(actionRule.steps.some(step => step.type === 'spend' || step.type === 'use')).toBe(false);
  });

  it.each([
    ['one die of 5 or higher destroys one layer', [1, 5, 2], 2, LAYER_REPORTS.saved(2)],
    ['a single 6 destroys one layer', [6, 1, 1], 2, LAYER_REPORTS.saved(2)],
    ['all dice of 4 or lower end the aura', [4, 4, 1], 0, LAYER_REPORTS.ended],
  ])('%s', async (_name, faces, pool, line) => {
    const c = carry(3);
    let next = 0;
    const result = await run(c, aura.name, 'action-defend', () => faces[next++]);
    expect(next).toBe(3);
    expect(c.resources!['test-layers']).toBe(pool);
    expect(result.reports).toEqual([line]);
    const roll = result.operations.find(op => op.type === 'roll')!;
    expect((roll.roll as { roll: { dice: Array<{ face: number }> } }).roll.dice.map(die => die.face)).toEqual(faces);
    // The effect carries the layers as its while-condition: it ends when the last layer is gone.
    const ended = settleEffects(c);
    expect(ended.problems).toEqual([]);
    expect(c.effects.map(effect => effect.name)).toEqual(pool > 0 ? [AURA_EFFECT] : []);
  });

  it('removes the last layer on a save and ends the aura through its lifecycle', async () => {
    const c = carry(1);
    const result = await run(c, aura.name, 'action-defend', () => 6);
    expect(result.reports).toEqual([LAYER_REPORTS.saved(0)]);
    expect(settleEffects(c).ended.map(effect => effect.name)).toEqual([AURA_EFFECT]);
  });

  it('is unavailable without layers or without the effect, before any roll', async () => {
    const empty = carry(0);
    const failed = await runRule({ ...sheetContext(empty, { sources: sheetSources(empty).sources }) }, source(empty, aura.name), 'action-defend');
    expect(failed.status).toBe('failed');
    const bare = carry(2);
    bare.effects = [];
    const blocked = await runRule({ ...sheetContext(bare, { sources: sheetSources(bare).sources }) }, source(bare, aura.name), 'action-defend');
    expect(blocked.status).toBe('failed');
    expect(JSON.stringify(blocked)).toContain('Required effect is not active');
  });
});

// ---- the real host path -------------------------------------------------------------------------------------------------------------
// The batches the runtime produces for the test entries (built by `buildBatch`, as the sheet sends them) are written to a
// fixture that `OnlineServerAutomationBatchTest` replays against the host, so a batch the host rejects, or a sheet it stores differently from
// the runtime's staged state, fails there. `ACTOR` stands for the Online Play character ID.
describe('batches for the host (read by OnlineServerAutomationBatchTest)', () => {
  const BATCHES = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/consumable-batches.json', import.meta.url));
  const jam = ENTRIES.jar;
  const aura = ENTRIES.aura;

  async function scenario(name: string, c: CharacterSheet, sourceName: string, rule: string, rollDie?: () => number) {
    const sources = sheetSources(c).sources;
    const src = sources.find(item => item.name === sourceName)!;
    const ctx = sheetContext(c, { sources, ...rollDie && { rollDice: dieByDie(rollDie) }, interactions: { requestDamage: async () => true } });
    const before = structuredClone(ctx.state);
    const start = structuredClone({ resources: c.resources, effects: c.effects, inventory: c.inventory, features: c.features });
    const result = await runRule(ctx, src, rule);
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    // The roll owner posts a requested damage roll before the commit; the sheet leaves it out of the batch.
    const sent = { ...result, operations: result.operations.filter(op => op.type !== 'requestDamage' && op.type !== 'requestChatRoll') };
    const request = buildBatch(before, sent, { actor: 'self', actors: { self: 'ACTOR' }, source: src, sources, rule });
    // What the host must store: the runtime's staged pools and quantities, then the lifecycle's settling of the effects.
    const after = structuredClone(c);
    after.resources = { ...after.resources, ...result.state.pools };
    settleEffects(after);
    const quantity = result.state.quantities[src.key];
    return { name, source: src.key, start, request,
      expected: { resources: after.resources, quantity: quantity === undefined || quantity <= 0 ? null : quantity, effects: after.effects.map(e => e.name) } };
  }

  function jamSheet(qty: number, pool: number): CharacterSheet {
    const c = sheet();
    c.inventory.push({ name: jam.name, type: 'consumable', qty, automation: automation(jam) });
    syncResources(c);
    c.resources = { 'test-portions': pool };
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  function auraSheet(layers: number): CharacterSheet {
    const c = sheet();
    const auraAutomation = automation(aura);
    c.features.push({ source: 'Class', name: aura.name, text: '', automation: auraAutomation });
    c.resources = { 'test-layers': layers };
    const applied = rule(auraAutomation, 'trigger-activate').steps.find(step => step.type === 'applyEffect') as Extract<Step, { type: 'applyEffect' }>;
    const { duration, ...definition } = applied.effect as Effect;
    c.effects.push({ ...definition, id: 'aura-1', until: duration, source: aura.name, sourceKey: 'aura', sourceActorId: 'ACTOR', params: {} } as unknown as ActiveEffect);
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  it('pins the batches of the runtime for every portion and layer outcome', async () => {
    let next = 0;
    const faces = (...list: number[]) => { next = 0; return () => list[next++]; };
    const scenarios = [
      await scenario('eat with portions left', jamSheet(2, 3), jam.name, 'action-eat'),
      await scenario('eat the last portion of one of two jars', jamSheet(2, 1), jam.name, 'action-eat'),
      await scenario('eat the last portion of the last jar', jamSheet(1, 1), jam.name, 'action-eat'),
      await scenario('throw one of two jars', jamSheet(2, 3), jam.name, 'action-throw'),
      await scenario('throw the last jar', jamSheet(1, 5), jam.name, 'action-throw'),
      await scenario('a layer is destroyed', auraSheet(3), aura.name, 'action-defend', faces(1, 5, 2)),
      await scenario('the last layer is destroyed', auraSheet(1), aura.name, 'action-defend', faces(6)),
      await scenario('every layer ends', auraSheet(2), aura.name, 'action-defend', faces(4, 1)),
    ];
    if (process.env.UPDATE_CONSUMABLES_FIXTURE) writeFileSync(BATCHES, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(BATCHES, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });

  it('blocks every action of an inventory source with none left, before any step runs', async () => {
    const c = jamSheet(0, 5);
    for (const rule of ['action-eat', 'action-throw']) {
      const sources = sheetSources(c).sources;
      const result = await runRule(sheetContext(c, { sources, interactions: { requestDamage: async () => true } }),
        sources.find(item => item.name === jam.name)!, rule);
      expect(result.status).toBe('failed');
      expect(JSON.stringify(result)).toContain(sharedText('blocked.noneLeft'));
    }
  });
});
