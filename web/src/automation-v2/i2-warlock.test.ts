// Task I2: Warlock Patron Dice (`ActionDef.patronDice`) and Favor spending (`ActionDef.spendFavor`, also on a roll trigger), with the
// level-based Patron Die. v1 resolves them on the Online Play host (`OnlineSessionServer.resolveWarlockAction`, covered by
// `OnlineSessionServerTest.warlockPatronActionsValidateSpendRollHealAndShareRestLimits`); the browser's v1 side is `actionBlocker`,
// `availableRollTriggers` and `patronSides`. `v1Host` below restates the host's code for the browser test; `OnlineSessionServerTest.warlockV1HostAndV2BatchesLeaveTheSameFavorAndHp` runs the real v1 host on the pinned scenarios' dice and compares (report wording is not compared: v2 words its lines differently). The batches the v2 runtime builds are pinned in
// a fixture that `AutomationBatchI2Test` replays against the host. `Automation.hopeReward` converts since task I8 (see i8-parity.test.ts).
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { actionBlocker, availableRollTriggers, sheetActions, syncResources, type Automation as V1Automation } from '../daggerheart/engine';
import { patronSides } from '../daggerheart/warlock';
import { v1CatalogText } from '../catalog-fixtures';
import { buildBatch } from './batch';
import { convertV1Automation } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { sheetContext, sheetSources } from './dispatch';
import { rollEventContext, rollEventData } from './roll-event';
import { runRule, type RuntimeSource } from './runtime';
import type { Automation, Category } from './schema';
import { actionReport, rollTriggerViews, ruleBlocker } from './surfaces';

type Entry = { id: string; name: string; features?: Array<{ name: string; automation?: V1Automation }> };
const classes = (JSON.parse(v1CatalogText('classes.json')) as { entries: Entry[] }).entries;
/** A real catalog feature's v1 automation; `without` drops the fields other tasks own so the rest converts. */
const feature = (entry: string, name: string, without: string[] = []): V1Automation => {
  const found = structuredClone(classes.find(item => item.id === entry)!.features!.find(item => item.name === name)!.automation!) as Record<string, unknown>;
  for (const key of without) delete found[key];
  return found as V1Automation;
};
const convert = (automation: unknown, category: Category = 'classes'): Automation => convertV1Automation(structuredClone(automation), category, '/automation');
const rule = (automation: Automation, id: string) => automation.rules.find(item => item.id === id)!;

function reason(fn: () => unknown): string {
  try { fn(); } catch (error) {
    if (error instanceof CatalogValidationError) return error.diagnostics.map(item => `${item.code} ${item.path}: ${item.message}`).join('\n');
    throw error;
  }
  return '';
}

const FAVOR: V1Automation = { classResourceOnly: true, resources: [{ id: 'favor', label: 'Favor', initial: 3 }] };
const WRATHFUL = 'warlock-pact-of-the-wrathful';
// The real feature automation of each Warlock feature; the fields other tasks own (effect steps K, mitigation L) are dropped.
const features = {
  deathless: () => feature('warlock-pact-of-the-endless-foundation', 'Deathless Embrace', ['steps']),
  ire: () => feature(`${WRATHFUL}-mastery`, 'Otherworldly Ire'),
  vengeance: () => feature(`${WRATHFUL}-foundation`, 'Deadly Vengeance', ['mitigation']),
  diminish: () => feature(`${WRATHFUL}-specialization`, 'Diminish My Foes'),
};
const ALL: Array<[string, () => V1Automation]> = [['Deathless Embrace', features.deathless], ['Otherworldly Ire', features.ire],
  ['Deadly Vengeance', features.vengeance], ['Diminish My Foes', features.diminish]];

function sheet(version: 1 | 2, level: number, favor = 12, hpOn = 4, hpSlots = 6, permanentHp = 0): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.activeWeapons = []; c.name = 'Hero';
  c.level = level;
  c.permanentHp = permanentHp; c.hp.slots = hpSlots; c.hp.on = hpOn; c.stress.on = 0; c.hope.on = 4;
  c.features = [['Favor', () => FAVOR] as [string, () => V1Automation], ...ALL].map(([name, make]) =>
    ({ source: 'Class', name, text: '', automation: version === 1 ? make() : convert(make()) as unknown as V1Automation }));
  syncResources(c);
  c.resources = { ...c.resources, favor };
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function source(c: CharacterSheet, name: string): RuntimeSource {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  return sources.find(item => item.name === name)!;
}

async function run(c: CharacterSheet, name: string, ruleId: string, amount: number, faces: number[], roll?: ReturnType<typeof rollEventData>) {
  const queue = [...faces];
  const sources = sheetSources(c).sources;
  const ctx = { ...sheetContext(c, { sources }), rollDie: () => queue.shift() ?? 1, interactions: { requestAmount: () => amount } };
  const src = source(c, name);
  const before = structuredClone(ctx.state);
  const result = await runRule(ctx, src, ruleId, roll && { roll });
  if (result.status !== 'completed') throw new Error(JSON.stringify(result));
  const found = src.automation.rules.find(item => item.id === ruleId)!;
  const report = actionReport(ctx, src, found, result, { actor: c.name });
  return { ctx, src, before, result, sources, report, rule: found };
}

type Mode = 'heal' | 'ire' | 'vengeance' | 'spendFavor';
const MODES: Array<[Mode, string, string]> = [['heal', 'Deathless Embrace', 'action-use'], ['ire', 'Otherworldly Ire', 'action-use'],
  ['vengeance', 'Deadly Vengeance', 'action-use'], ['spendFavor', 'Diminish My Foes', 'action-use']];

/**
 * `OnlineSessionServer.resolveWarlockAction` restated: after the declared cost (Vengeance pays 1 Favor, nothing else any) the host
 * pays `amount` Favor (Vengeance: none), rolls `amount` Patron Dice of `patronSides` and applies the mode.
 */
function v1Host(mode: Mode, c: CharacterSheet, amount: number, faces: number[]) {
  const vengeance = mode === 'vengeance';
  const max = vengeance ? c.hp.slots : c.resources!.favor;
  if (!Number.isInteger(amount) || amount < 1 || amount > max) throw new Error(`Enter a whole number from 1 to ${max}`);
  let favor = c.resources!.favor - (vengeance ? 1 : amount);
  let hpOn = c.hp.on;
  const lines: string[] = [];
  if (mode === 'spendFavor') {
    lines.push(`After a successful action roll with Hope, the target marks ${amount} Stress.`);
    return { favor, hpOn, lines };
  }
  const sides = c.level >= 5 ? 8 : 6;
  const dice = faces.slice(0, amount);
  lines.push(`Rolled ${amount}d${sides}: [${dice.join(', ')}].`);
  const hits = dice.filter(n => n >= 4).length;
  if (mode === 'heal') {
    const cleared = Math.max(0, Math.min(hits, hpOn - Math.min(c.hp.slots, c.permanentHp ?? 0)));
    hpOn -= cleared;
    lines.push(`${hits} results of 4+: cleared ${cleared} HP.`);
  } else if (mode === 'vengeance') lines.push(`For ${amount} HP marked from the attack, the attacker marks ${hits} HP (one per 4+).`);
  else lines.push(`Highest result: ${Math.max(...dice)}. Target that many creatures within Close range; each target marks 1 HP.`);
  return { favor, hpOn, lines };
}

describe('I2 conversion', () => {
  it('converts Deathless Embrace (heal) into an amount, a Favor spend, level-scaled Patron Dice and a clear of HP', () => {
    const converted = convert(features.deathless());
    expect(rule(converted, 'pool-bindings').steps).toEqual([{ type: 'bindPool', id: 'favor', pool: 'favor', access: 'write' }]);
    expect(rule(converted, 'action-use').steps.map(step => step.type)).toEqual(['requestAmount', 'spend', 'use', 'let', 'roll', 'forEach',
      'report', 'forEach', 'let', 'change', 'report']);
    expect(rule(converted, 'action-use').steps[0]).toMatchObject({ type: 'requestAmount', min: 1, max: { expr: 'resources["favor"]' }, as: 'amount',
      unavailable: 'Not enough Favor' });
    expect(rule(converted, 'action-use').steps[3]).toEqual({ type: 'let', as: 'patronSides', value: { expr: 'actor.level >= 5 ? 8 : 6' } });
    expect(rule(converted, 'action-use').presentation).toEqual({ explicitReport: true });
  });

  it('pays Vengeance by its declared cost only and rolls one Patron Die per HP marked', () => {
    const steps = rule(convert(features.vengeance()), 'action-use').steps;
    expect(steps.filter(step => step.type === 'spend')).toEqual([{ type: 'spend', resource: { resource: 'favor' }, amount: 1 }]);
    expect(steps[0]).toEqual({ type: 'require', when: { expr: 'resources["favor"] >= 1' }, unavailable: 'Not enough Favor' });
    expect(steps[1]).toMatchObject({ type: 'requestAmount', prompt: 'HP marked from the attack', max: { expr: 'actor.tracks.hp.max' } });
  });

  it('keeps Ire\'s and Diminish\'s uses and gates, and converts Diminish\'s roll trigger beside its action', () => {
    expect(rule(convert(features.ire()), 'limits').steps).toEqual([{ type: 'counter', id: 'source', max: 1, per: 'rest' }]);
    const diminish = convert(features.diminish());
    expect(rule(diminish, 'action-use').steps.map(step => step.type)).toEqual(['requestAmount', 'spend', 'report']);
    const trigger = rule(diminish, 'trigger-use');
    expect(trigger.trigger).toMatchObject({ type: 'roll', phase: 'after', on: 'action', activation: 'optional' });
    expect(trigger.condition).toEqual({ expr: '(event.roll.kind != "damage") && (!event.roll.critical && event.roll.outcome == "hope") && ((!event.roll.successKnown || event.roll.total >= event.roll.difficulty))' });
    expect(trigger.steps.map(step => step.type)).toEqual(['requestAmount', 'spend', 'report']);
  });

  const action = (extra: Record<string, unknown>) => ({ actions: [{ id: 'use', label: 'Use', ...extra }] });
  it.each([
    ['Vengeance without the declared Favor cost (v1 reports a payment it never makes)', action({ patronDice: 'vengeance' }), '/actions/0/cost'],
    ['Vengeance with a larger cost', action({ patronDice: 'vengeance', cost: { favor: 2 } }), '/actions/0/cost'],
    ['patronDice beside spendFavor', action({ patronDice: 'heal', spendFavor: true }), '/actions/0/spendFavor'],
    ['an unknown Patron Dice mode', action({ patronDice: 'smite' }), '/actions/0/patronDice'],
    ['patronDice beside selectAmount', action({ patronDice: 'heal', selectAmount: { resource: 'favor', label: 'x' } }), '/actions/0/selectAmount'],
    ['spendFavor beside a damage roll', action({ spendFavor: true, damage: { dice: '1d6' } }), '/actions/0/damage'],
    ['patronDice on a roll trigger', { rollTriggers: [{ id: 't', label: 'T', on: 'action', patronDice: 'heal' }] }, '/rollTriggers/0/patronDice'],
    ['spendFavor on a roll option', { rollOptions: [{ id: 'o', label: 'O', roll: 'action', spendFavor: true }] }, '/rollOptions/0/spendFavor'],
  ])('rejects %s at the original path', (_name, input, path) => {
    expect(reason(() => convert(input))).toContain(path);
  });

  it('ignores spendFavor: false, as v1 does', () => {
    expect(rule(convert(action({ spendFavor: false })), 'action-use').steps).toEqual([]);
  });
});

describe('I2 browser parity: availability', () => {
  it.each(MODES)('%s: Favor shortage and Favor available read as v1 does', async (_mode, name, ruleId) => {
    for (const favor of [0, 1, 5]) {
      const c1 = sheet(1, 3, favor);
      const auto = c1.features.find(f => f.name === name)!.automation!;
      const v1 = actionBlocker(c1, `feat:${name}`, auto, sheetActions(auto)[0]);
      const c2 = sheet(2, 3, favor);
      const src = source(c2, name);
      const v2 = await ruleBlocker(sheetContext(c2, { sources: sheetSources(c2).sources }), src, rule(src.automation, ruleId));
      expect(v2 ?? null, `${name} with ${favor} Favor`).toBe(v1);
    }
  });

  it('level 5 turns the Patron Die from a d6 into a d8, as patronSides does', async () => {
    for (const level of [1, 4, 5, 9]) {
      const c1 = sheet(1, level);
      const c2 = sheet(2, level);
      const { result } = await run(c2, 'Deathless Embrace', 'action-use', 2, [1, 1]);
      const roll = result.operations.find(op => op.type === 'roll') as unknown as { roll: { roll: { dice: Array<{ sides: number }> } } };
      expect(roll.roll.roll.dice.map(die => die.sides), `level ${level}`).toEqual([patronSides(c1), patronSides(c1)]);
    }
  });
});

describe('I2 host parity: the staged result equals v1\'s host result', () => {
  const cases: Array<[Mode, string, number, number, number[]]> = [
    ['heal', 'three dice, two results of 4+', 3, 3, [5, 2, 4]],
    ['heal', 'no results of 4+', 2, 3, [1, 3]],
    ['heal', 'more results than marked HP', 4, 5, [6, 6, 4, 5]],
    ['ire', 'level 5 d8s', 3, 5, [7, 2, 8]],
    ['vengeance', 'two HP marked', 2, 3, [4, 3]],
    ['spendFavor', 'two Favor', 2, 3, []],
  ];
  it.each(cases)('%s (%s) at level %i... pays, rolls and reports like v1', async (mode, _name, amount, level, faces) => {
    const entry = MODES.find(item => item[0] === mode)!;
    const hpOn = mode === 'heal' && amount === 4 ? 3 : 4;
    const v1 = v1Host(mode, sheet(1, level, 12, hpOn), amount, faces);
    const c2 = sheet(2, level, 12, hpOn);
    const { result, report } = await run(c2, entry[1], entry[2], amount, faces);
    expect(result.state.pools?.favor).toBe(v1.favor);
    expect(result.state.actors.self.tracks.hp.marked).toBe(v1.hpOn);
    // The cost line is generated ("spent N Favor", v1: "Spent N Favor."); the rest of v1's lines are the rule's own.
    expect(report.lines.slice(1)).toEqual(v1.lines);
    expect(report.lines[0]).toBe(`spent ${mode === 'vengeance' ? 1 : amount} Favor`);
  });

  it('heal stops at the healing floor of permanently marked HP and locked HP, as v1 does', async () => {
    // 4 HP marked, 3 permanently: two results of 4+ clear only 1 HP.
    const v1 = v1Host('heal', sheet(1, 3, 12, 4, 6, 3), 2, [5, 6]);
    expect(v1.hpOn).toBe(3);
    const c = sheet(2, 3, 12, 4, 6, 3);
    const { result, report } = await run(c, 'Deathless Embrace', 'action-use', 2, [5, 6]);
    expect(result.state.actors.self.tracks.hp.marked).toBe(3);
    expect(report.lines.at(-1)).toBe('2 results of 4+: cleared 1 HP.');
    // Locked HP (Volatile Toxins) counts the same, and with the floor reached nothing clears.
    const locked = sheet(2, 3, 12, 4, 6, 1);
    locked.effects.push({ id: 'lock', name: 'Volatile Toxins', kind: 'debuff', until: 'rest', lockedHp: 3 } as never);
    const again = await run(locked, 'Deathless Embrace', 'action-use', 2, [5, 6]);
    expect(again.result.state.actors.self.tracks.hp.marked).toBe(4);
    expect(again.report.lines.at(-1)).toBe('2 results of 4+: cleared 0 HP.');
  });

  it('shares the uses of the source: Deathless Embrace is once per rest, as v1', async () => {
    const c = sheet(2, 3);
    const first = await run(c, 'Deathless Embrace', 'action-use', 1, [5]);
    const used = structuredClone(c);
    used.automationState = { version: 1, sources: structuredClone(first.result.state.sources) } as never;
    const again = source(used, 'Deathless Embrace');
    const v2 = await ruleBlocker(sheetContext(used, { sources: sheetSources(used).sources }), again, rule(again.automation, 'action-use'));
    const c1 = sheet(1, 3);
    c1.usage['feat:Deathless Embrace'] = { used: 1, per: 'rest' };
    const auto = c1.features.find(f => f.name === 'Deathless Embrace')!.automation!;
    expect(v2).toBe(actionBlocker(c1, 'feat:Deathless Embrace', auto, sheetActions(auto)[0]));
    expect(v2).toBeTruthy();
  });

  it('rejects an amount outside 1..max like v1 (the dialog bounds), without paying anything', async () => {
    for (const amount of [0, 13]) {
      const c = sheet(2, 3);
      const sources = sheetSources(c).sources;
      const ctx = { ...sheetContext(c, { sources }), interactions: { requestAmount: () => amount } };
      const result = await runRule(ctx, source(c, 'Deathless Embrace'), 'action-use');
      expect(result.status).toBe('failed');
      expect(c.resources!.favor).toBe(12);
    }
  });
});

describe('I2 Diminish My Foes roll trigger parity', () => {
  const duality = (hope: number, fear: number, total: number, difficulty?: number, tags = ['action']) => ({ hope, fear, total, difficulty, tags });
  const contexts: Array<[string, ReturnType<typeof duality>, string?]> = [
    ['a Hope action roll', duality(10, 3, 15)],
    ['a Hope attack action roll', duality(10, 3, 15, undefined, ['attack', 'action'])],
    ['a Fear roll', duality(2, 3, 15)],
    ['a critical roll', duality(5, 5, 15)],
    ['a missed roll with Hope', duality(10, 3, 15, 99)],
    ['a met difficulty', duality(10, 3, 15, 15)],
    ['a Hope reaction roll', duality(10, 3, 15, undefined, ['reaction'])],
    ['a damage roll', duality(10, 3, 15, undefined, ['damage'])],
  ];
  it.each(contexts)('is offered on %s exactly when v1 offers it', async (_name, roll) => {
    const damage = roll.tags.includes('damage');
    const kind = damage ? 'damage' : roll.tags.includes('reaction') ? 'reaction' : 'action';
    const c1 = sheet(1, 3);
    const v1 = availableRollTriggers(c1, { source: roll.tags.join(','), hope: roll.hope, fear: roll.fear, total: roll.total,
      ...roll.difficulty !== undefined && { difficulty: roll.difficulty }, ...damage && { kind: 'damage' } })
      .filter(item => item.source === 'Diminish My Foes').length;
    const c2 = sheet(2, 3);
    const sources = sheetSources(c2).sources;
    const posted = rollEventData(rollEventContext({ kind, tags: roll.tags }), {
      total: roll.total, ...!damage && { duality: { hope: roll.hope, fear: roll.fear } }, ...roll.difficulty !== undefined && { difficulty: roll.difficulty } });
    const views = await rollTriggerViews(sheetContext(c2, { sources }), sources, posted, { actor: 'self' }, () => ({ actor: c2.name }));
    expect(views.filter(view => view.source.name === 'Diminish My Foes').length).toBe(v1);
  });

  it('pays the chosen Favor and reports the Stress the target marks', async () => {
    const c = sheet(2, 3);
    const posted = rollEventData(rollEventContext({ kind: 'action', tags: ['action'] }), { total: 15, duality: { hope: 10, fear: 3 } });
    const { result, report } = await run(c, 'Diminish My Foes', 'trigger-use', 2, [], posted);
    expect(result.state.pools?.favor).toBe(10);
    expect(report.lines).toEqual(['spent 2 Favor', 'After a successful action roll with Hope, the target marks 2 Stress.']);
  });
});

// ---- the real host path ---------------------------------------------------------------------------------------------------------
// The batches the v2 runtime produces (built by `buildBatch`, as the sheet sends them) are written to a fixture that
// `AutomationBatchI2Test` replays against the host: a batch it rejects, or a sheet it stores differently from the runtime's staged
// state, fails there. `ACTOR` stands for the character ID.
describe('I2 batches for the host (read by AutomationBatchI2Test)', () => {
  const BATCHES = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/i2-warlock-batches.json', import.meta.url));

  async function scenario(name: string, mode: Mode, level: number, amount: number, faces: number[], hpOn = 4, permanentHp = 0) {
    const entry = MODES.find(item => item[0] === mode)!;
    const c = sheet(2, level, 12, hpOn, 6, permanentHp);
    const { src, before, result, sources } = await run(c, entry[1], entry[2], amount, faces);
    const request = buildBatch(before, result, { actor: 'self', actors: { self: 'ACTOR' }, source: src, sources, rule: entry[2] });
    // Only the Favor feature (the pool's owner) and the acting feature go to the host.
    const kept = c.features.filter(item => item.name === 'Favor' || item.name === entry[1]);
    const keys = new Set(kept.map(item => item.instanceId));
    const states = Object.fromEntries(Object.entries(c.automationState?.sources ?? {}).filter(([key]) => keys.has(key)));
    const start = structuredClone({ level: c.level, permanentHp: c.permanentHp, hp: c.hp, stress: c.stress, hope: c.hope, armorTrack: c.armorTrack, resources: c.resources,
      features: kept, ...c.automationState && { automationState: { ...c.automationState, sources: states } } });
    const v1 = v1Host(mode, sheet(1, level, 12, hpOn, 6, permanentHp), amount, faces);
    return { name, source: src.key, start, request, v1: { key: `feat:${entry[1]}`, amount, faces, level, hpOn, permanentHp }, expected: { resources: { favor: v1.favor }, hpOn: v1.hpOn } };
  }

  it('pins the batches of the runtime for every Patron Dice mode, matching v1\'s host result', async () => {
    const scenarios = [
      await scenario('heal: two of three dice clear HP', 'heal', 3, 3, [5, 2, 4]),
      await scenario('heal: no result of 4+', 'heal', 3, 2, [1, 3]),
      await scenario('heal: more results than marked HP', 'heal', 3, 4, [6, 6, 4, 5], 3),
      await scenario('heal: stops at the healing floor of permanently marked HP', 'heal', 3, 2, [5, 6], 4, 3),
      await scenario('ire: level 5 d8s', 'ire', 5, 3, [7, 2, 8]),
      await scenario('vengeance: two HP marked', 'vengeance', 3, 2, [4, 3]),
      await scenario('diminish: two Favor', 'spendFavor', 3, 2, []),
    ];
    if (process.env.UPDATE_I2_FIXTURE) writeFileSync(BATCHES, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(BATCHES, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});

describe('I2 hopeReward converts since I8', () => {
  it.each([
    ['Warlock Favor', { favor: 1, roll: 'action' }],
    ['Seraph Ethereal Visage', { removeFear: 1, roll: 'trait:Presence' }],
    ['Slayer Dice', { resource: 'slayer-dice', amount: 1, roll: 'action' }],
  ])('converts %s to an alternative roll reward rule', (_name, hopeReward) => {
    expect(convert({ hopeReward }).rules.some(rule => rule.steps.some(step => step.type === 'rollReward' && step.instead))).toBe(true);
  });
});
