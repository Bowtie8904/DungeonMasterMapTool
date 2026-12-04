// Task G3d: consumables and tokens (all `ActionDef`): `portions`, `layerRoll` and `selectedAmount` convert; `castTokens` and
// `spentTokenDamage` stay blocked (see the last describe). Boomberry Jam's portions run the converted rules through the v2 runtime
// and the host's commit (`AutomationBatch.apply`, mirrored in `commit` below) against the states v1's browser path gave (that
// path is retired, task M2); layerRoll's v1 behaviour is the host's (`OnlineSessionServer`, covered by
// `OnlineSessionServerTest`), restated here. The converted entries are pinned in a fixture the Java host tests read too.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet, type InventoryItem } from '../daggerheart/data';
import { syncResources, type ActiveEffect } from '../daggerheart/engine';
import { v1CatalogText } from '../catalog-fixtures';
import { buildBatch } from './batch';
import { convertV1Automation } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { sheetContext, sheetSources } from './dispatch';
import { settleEffects } from './lifecycle';
import { runRule, type Operation, type RuntimeSource } from './runtime';
import type { Automation, Category, Effect, Step } from './schema';
import type { Automation as V1Automation } from './v1-types';

type Entry = { id: string; name: string; automation?: V1Automation };
const catalog = (file: string): Entry[] =>
  JSON.parse(v1CatalogText(file)).entries;
const entry = (file: string, id: string): Entry => structuredClone(catalog(file).find(item => item.id === id)!);
const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/g3d-conversions.json', import.meta.url));

// Task TX3a: `name` names the converted texts as the row that holds it shows them.
const convert = (automation: unknown, category: Category = 'consumables', name?: string): Automation =>
  convertV1Automation(structuredClone(automation), category, '/automation', new Map(), undefined, name, name === undefined ? undefined : { source: name });
const rule = (automation: Automation, id: string) => automation.rules.find(item => item.id === id)!;

function reason(fn: () => unknown): string {
  try { fn(); } catch (error) {
    if (error instanceof CatalogValidationError) return error.diagnostics.map(item => `${item.code} ${item.path}: ${item.message}`).join('\n');
    throw error;
  }
  return '';
}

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
    // An emptied stack leaves the sheet, as in v1 and in the host's batch.
    item.qty -= Number(op.amount);
    if (item.qty <= 0) c.inventory = c.inventory.filter(row => row !== item);
  }
  expect(syncAutomationState(c)).toBeUndefined();
}

async function run(c: CharacterSheet, name: string, rule: string, rollDie?: () => number) {
  const ctx = { ...sheetContext(c, { sources: sheetSources(c).sources, rollDie, interactions: { requestDamage: async () => true } }) };
  const result = await runRule(ctx, source(c, name), rule);
  if (result.status !== 'completed') throw new Error(JSON.stringify(result));
  commit(c, result.operations, result.state.pools);
  return result;
}

describe('G3d portions conversion', () => {
  const jam = (extra: Record<string, unknown> = {}) => ({
    resources: [{ id: 'bites', label: 'Bites', initial: 3, max: 3 }, { id: 'sips', label: 'Sips', initial: '@level', max: 6 }],
    actions: [
      { id: 'eat', label: 'Eat', portions: 'bites', cost: { bites: 1 } },
      { id: 'sip', label: 'Sip', portions: 'sips', cost: { sips: 2 } },
      { id: 'keep', label: 'Keep', portions: 'bites', keepItem: true },
      { id: 'throw', label: 'Throw' },
    ],
    ...extra,
  });

  it('keeps the unit while portions remain, and uses it up with a refill of every portion pool when the pool is empty', () => {
    const converted = convert(jam());
    const refill: Step[] = [
      { type: 'change', resource: { resource: 'bites' }, operation: 'set', amount: 3 },
      { type: 'change', resource: { resource: 'sips' }, operation: 'set', amount: { expr: 'min(max(0, actor.level), 6)' } },
      { type: 'consumeItem', amount: 1 }];
    expect(rule(converted, 'action-eat').steps).toEqual([
      { type: 'spend', resource: { resource: 'bites' }, amount: 1 },
      { type: 'branch', condition: { expr: 'resources["bites"] <= 0' }, then: refill }]);
    expect(rule(converted, 'action-sip').steps.at(-1)).toEqual({ type: 'branch', condition: { expr: 'resources["sips"] <= 0' }, then: refill });
    // An action without portions uses the unit up at once (and refills); keepItem never does, whatever its pool.
    expect(rule(converted, 'action-throw').steps).toEqual(refill);
    expect(rule(converted, 'action-keep').steps).toEqual([]);
  });

  it('refills only the pools of the actions, not of conditional actions, as v1 does', () => {
    const converted = convert({ resources: [{ id: 'a', label: 'A', initial: 2 }, { id: 'b', label: 'B', initial: 4 }],
      actions: [{ id: 'eat', label: 'Eat', portions: 'a' }],
      conditionalActions: [{ id: 'other', label: 'Other', portions: 'b', requiresResource: 'a' }] });
    expect(rule(converted, 'action-eat').steps).toEqual([{ type: 'branch', condition: { expr: 'resources["a"] <= 0' },
      then: [{ type: 'change', resource: { resource: 'a' }, operation: 'set', amount: 2 }, { type: 'consumeItem', amount: 1 }] }]);
    expect(rule(converted, 'action-other').steps.at(-1)).toEqual({ type: 'branch', condition: { expr: 'resources["b"] <= 0' },
      then: [{ type: 'change', resource: { resource: 'a' }, operation: 'set', amount: 2 }, { type: 'consumeItem', amount: 1 }] });
  });

  it('rejects the forms v1 does not read or cannot be reproduced', () => {
    expect(reason(() => convert(jam(), 'items'))).toContain('v1-ambiguous /automation/actions/0/portions');
    expect(reason(() => convert({ actions: [{ id: 'eat', label: 'Eat', portions: 'ghost' }] }))).toContain('v1-reference /automation/actions/0/portions');
    expect(reason(() => convert({ resources: [{ id: 'a', label: 'A', initial: 1 }],
      conditionalActions: [{ id: 'eat', label: 'Eat', portions: 'ghost' }] }))).toContain('v1-reference');
    // Only a sheet action reads portions.
    const option = { resources: [{ id: 'a', label: 'A', initial: 1 }], rollOptions: [{ id: 'o', label: 'O', roll: 'action', portions: 'a' }] };
    expect(reason(() => convert(option))).toContain('Unsupported v1 field "portions"');
    const trigger = { resources: [{ id: 'a', label: 'A', initial: 1 }], rollTriggers: [{ id: 't', label: 'T', on: 'action', portions: 'a' }] };
    expect(reason(() => convert(trigger))).toContain('Unsupported v1 field "portions"');
  });
});

describe('G3d portions parity with v1 (Boomberry Jam)', () => {
  const jam = entry('consumables', 'boomberry-jam');

  function carry(c: CharacterSheet, qty: number): InventoryItem {
    const row: InventoryItem = { name: jam.name, type: 'consumable', qty, automation: convert(jam.automation, 'consumables', jam.name) as unknown as V1Automation };
    c.inventory.push(row);
    syncResources(c);
    expect(syncAutomationState(c)).toBeUndefined();
    return row;
  }

  // A v2 pool nobody wrote yet holds the initial value its resource declares.
  const state = (c: CharacterSheet) => ({ qty: c.inventory[0]?.qty ?? 0, pool: c.resources!.jam_portions ?? 5 });

  it.each([[2], [1]])('eats every portion and throws the jar like v1 with %i jars', async qty => {
    const c2 = sheet();
    carry(c2, qty);
    const out: unknown[] = [state(c2)];
    for (const id of ['eat', 'eat', 'eat', 'eat', 'eat', 'throw', 'eat', 'throw']) {
      if (!c2.inventory.length) break;
      await run(c2, jam.name, `action-${id}`);
      out.push({ id, ...state(c2) });
    }
    // v1's sheet button (runActionDetailed + useConsumableUnit, retired in task M2) gave these states.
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
    expect(c2.resources!.jam_portions ?? 5).toBe(5);
  });
});

describe('G3d selectedAmount', () => {
  const spend = (extra: Record<string, unknown>) => ({ resources: [{ id: 'tokens', label: 'Tokens', initial: 3 }],
    actions: [{ id: 'burn', label: 'Burn', selectAmount: { resource: 'tokens', label: 'Tokens to burn' }, ...extra }] });

  it('is replaced by the chosen amount in v1, so it converts exactly like the action without it', () => {
    expect(convert(spend({ selectedAmount: 7 }), 'domain-cards')).toEqual(convert(spend({}), 'domain-cards'));
  });

  it('is rejected without a chosen amount, or when a text previews it', () => {
    expect(reason(() => convert({ actions: [{ id: 'burn', label: 'Burn', selectedAmount: 2 }] }, 'domain-cards')))
      .toContain('v1-ambiguous /automation/actions/0/selectedAmount');
    expect(reason(() => convert(spend({ selectedAmount: 2, texts: { button: 'Burn {amount}' } }), 'domain-cards')))
      .toContain('v1-ambiguous /automation/actions/0/texts');
    expect(reason(() => convert(spend({ selectedAmount: 'many' }), 'domain-cards'))).toContain('/automation/actions/0/selectedAmount');
  });
});

describe('G3d layerRoll (Confusing Aura)', () => {
  const aura = entry('domain-cards', 'confusing-aura');
  const converted = convert(aura.automation, 'domain-cards', aura.name);
  const actionRule = rule(converted, 'action-defend');

  function carry(layers: number): CharacterSheet {
    const c = sheet();
    c.features.push({ source: 'Class', name: aura.name, text: '', automation: converted as unknown as V1Automation });
    c.resources = { 'aura-layers': layers };
    // The effect the activation trigger applies, as the host stores an applied effect.
    const applied = rule(converted, 'trigger-activate').steps.find(step => step.type === 'applyEffect') as Extract<Step, { type: 'applyEffect' }>;
    const { duration, ...definition } = applied.effect as Effect;
    c.effects.push({ ...definition, id: 'aura-1', until: duration, source: aura.name, sourceKey: 'aura', sourceActorId: 'self', params: {} } as unknown as ActiveEffect);
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  it('rolls the layers with a roll step, clears one layer or all of them and reports like the host of v1', () => {
    expect(actionRule.steps.map(step => step.type)).toEqual(['require', 'require', 'roll', 'forEach', 'branch']);
    expect(actionRule.steps[2]).toEqual({ type: 'roll', dice: { count: { expr: 'resources["aura-layers"]' }, sides: 6 },
      label: 'Roll Confusing Aura layers', as: 'layerRoll' });
    expect(actionRule.presentation?.noReport).toBeUndefined();
    expect(actionRule.steps.some(step => step.type === 'spend' || step.type === 'use')).toBe(false);
  });

  it.each([
    ['one die of 5 or higher destroys one layer', [1, 5, 2], 2, 'Attack fails; one layer is destroyed. 2 layers remain.'],
    ['a single 6 destroys one layer', [6, 1, 1], 2, 'Attack fails; one layer is destroyed. 2 layers remain.'],
    ['all dice of 4 or lower end the aura', [4, 4, 1], 0, 'All dice were 4 or lower: take the damage and Confusing Aura ends.'],
  ])('%s', async (_name, faces, pool, line) => {
    const c = carry(3);
    let next = 0;
    const result = await run(c, aura.name, 'action-defend', () => faces[next++]);
    expect(next).toBe(3);
    expect(c.resources!['aura-layers']).toBe(pool);
    expect(result.reports).toEqual([line]);
    const roll = result.operations.find(op => op.type === 'roll')!;
    expect((roll.roll as { roll: { dice: Array<{ face: number }> } }).roll.dice.map(die => die.face)).toEqual(faces);
    // The converted effect carries the layers as its while-condition: it ends when the last layer is gone.
    const ended = settleEffects(c);
    expect(ended.problems).toEqual([]);
    expect(c.effects.map(effect => effect.name)).toEqual(pool > 0 ? ['Confusing Aura'] : []);
  });

  it('removes the last layer on a save and ends the aura through its lifecycle', async () => {
    const c = carry(1);
    const result = await run(c, aura.name, 'action-defend', () => 6);
    expect(result.reports).toEqual(['Attack fails; one layer is destroyed. 0 layers remain.']);
    expect(settleEffects(c).ended.map(effect => effect.name)).toEqual(['Confusing Aura']);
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

  it('is rejected beside the forms v1 shares the roll card with, and without a host-owned action', () => {
    const action = (extra: Record<string, unknown>) => ({ resources: [{ id: 'layers', label: 'Layers', initial: 0 }],
      actions: [{ id: 'roll', label: 'Roll', hostOwned: true, layerRoll: 'layers', ...extra }] });
    expect(() => convert(action({}), 'domain-cards')).not.toThrow();
    expect(reason(() => convert(action({ hostOwned: undefined }), 'domain-cards'))).toContain('v1-ambiguous /automation/actions/0/layerRoll');
    expect(reason(() => convert(action({ actionRoll: { trait: 'agility' } }), 'domain-cards'))).toContain('/automation/actions/0/layerRoll');
    for (const field of ['damage', 'steps', 'report'])
      expect(reason(() => convert(action({ [field]: field === 'steps' ? [] : field === 'damage' ? { dice: '1d6', fixed: true } : { text: 'x' } }), 'domain-cards')))
        .toContain(`v1-ambiguous /automation/actions/0/${field}`);
    expect(reason(() => convert(action({ cost: { layers: 1 } }), 'domain-cards'))).toContain('/automation/actions/0/cost/layers');
    expect(reason(() => convert({ actions: [{ id: 'roll', label: 'Roll', hostOwned: true, layerRoll: 'ghost' }] }, 'domain-cards')))
      .toContain('/automation/actions/0/layerRoll');
  });
});

describe('G3d castTokens and spentTokenDamage (converted since task Z4: requestRoll.record, z4-remaining.test.ts)', () => {
  it('converts Unleash Chaos, and rejects the forms v1 never records or reads', () => {
    const unleash = entry('domain-cards', 'unleash-chaos');
    expect(JSON.stringify(convert(unleash.automation, 'domain-cards'))).toContain('"record":{"tokens"');
    // v1's host records the tokens only on a hostRollAction's action roll, and rolls them only for a host-owned trigger.
    expect(reason(() => convert({ actions: [{ id: 'cast', label: 'Cast', castTokens: { resource: 'chaos', sides: 10 } }] }, 'domain-cards')))
      .toContain('only on a hostRollAction');
    expect(reason(() => convert({ conditionalRollTriggers: [{ id: 'damage', label: 'D', on: 'card:Unleash Chaos', spentTokenDamage: { sides: 10 } }] }, 'domain-cards')))
      .toContain('only for a host-owned trigger');
  });
});

describe('G3d conversion fixtures (read by the host tests)', () => {
  const converted = () => ({
    'boomberry-jam': convert(entry('consumables', 'boomberry-jam').automation, 'consumables', entry('consumables', 'boomberry-jam').name),
    'confusing-aura': convert(entry('domain-cards', 'confusing-aura').automation, 'domain-cards', entry('domain-cards', 'confusing-aura').name),
  });

  it('pins the converted maintained entries', () => {
    if (process.env.UPDATE_G3D_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify(converted(), null, 2)}\n`);
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(JSON.parse(JSON.stringify(converted())));
  });
});

// ---- the real host path -------------------------------------------------------------------------------------------------------------
// The batches the v2 runtime produces for the converted entries (built by `buildBatch`, as the sheet sends them) are written to a
// fixture that `OnlineSessionServerTest` replays against the host, so a batch the host rejects, or a sheet it stores differently from
// the runtime's staged state, fails there. `ACTOR` stands for the Online Play character ID.
describe('G3d batches for the host (read by OnlineSessionServerTest)', () => {
  const BATCHES = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/g3d-batches.json', import.meta.url));
  const jam = entry('consumables', 'boomberry-jam');
  const aura = entry('domain-cards', 'confusing-aura');

  async function scenario(name: string, c: CharacterSheet, sourceName: string, rule: string, rollDie?: () => number) {
    const sources = sheetSources(c).sources;
    const src = sources.find(item => item.name === sourceName)!;
    const ctx = sheetContext(c, { sources, rollDie, interactions: { requestDamage: async () => true } });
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
    c.inventory.push({ name: jam.name, type: 'consumable', qty, automation: convert(jam.automation, 'consumables', jam.name) as unknown as V1Automation });
    syncResources(c);
    c.resources = { jam_portions: pool };
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  function auraSheet(layers: number): CharacterSheet {
    const c = sheet();
    const converted = convert(aura.automation, 'domain-cards', aura.name);
    c.features.push({ source: 'Class', name: aura.name, text: '', automation: converted as unknown as V1Automation });
    c.resources = { 'aura-layers': layers };
    const applied = rule(converted, 'trigger-activate').steps.find(step => step.type === 'applyEffect') as Extract<Step, { type: 'applyEffect' }>;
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
    if (process.env.UPDATE_G3D_FIXTURE) writeFileSync(BATCHES, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(BATCHES, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });

  it('blocks every action of an inventory source with none left, before any step runs', async () => {
    const c = jamSheet(0, 5);
    for (const rule of ['action-eat', 'action-throw']) {
      const sources = sheetSources(c).sources;
      const result = await runRule(sheetContext(c, { sources, interactions: { requestDamage: async () => true } }),
        sources.find(item => item.name === jam.name)!, rule);
      expect(result.status).toBe('failed');
      expect(JSON.stringify(result)).toContain('None left');
    }
  });
});
