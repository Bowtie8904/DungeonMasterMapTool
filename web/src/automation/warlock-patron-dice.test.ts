// Warlock Patron Dice and Favor spending (also on a roll trigger), with the level-based Patron Die. `warlockRules` below states the
// Warlock rules as plain code; the runtime's staged results must equal it. The feature automation is frozen in
// test-support/fixtures/automation/warlock-patron-dice.json. The batches the runtime builds are pinned in a fixture that `AutomationBatchI2Test` replays against
// the host.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { syncResources } from '../daggerheart/engine';
import { buildBatch } from '../daggerheart/automation/batch';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { rollEventContext, rollEventData } from './roll-event';
import { runRule, type RuntimeSource } from './runtime';
import type { Automation } from './schema';
import { actionReport, rollTriggerViews, ruleBlocker } from '../daggerheart/automation/surfaces';
import FIXTURES from '../test-support/fixtures/automation/warlock-patron-dice.json';
import { sharedText } from '../daggerheart/text-catalog';
import { noUsesLeftText } from '../daggerheart/texts';

/** The generated cost line of `amount` Favor. */
const spentFavor = (amount: number) => sharedText('report.spent', { cost: sharedText('cost.part', { amount, resource: 'Favor' }) });

const rule = (automation: Automation, id: string) => automation.rules.find(item => item.id === id)!;

/** The Favor pool feature and the Warlock features (Patron Dice and Favor spending only), frozen. */
const FEATURES = FIXTURES as unknown as Record<string, Automation>;

function sheet(level: number, favor = 12, hpOn = 4, hpSlots = 6, permanentHp = 0): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.activeWeapons = []; c.name = 'Hero';
  c.level = level;
  c.permanentHp = permanentHp; c.hp.slots = hpSlots; c.hp.on = hpOn; c.stress.on = 0; c.hope.on = 4;
  c.features = Object.entries(FEATURES).map(([name, automation]) => ({ source: 'Class', name, text: '', automation: structuredClone(automation) }));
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
 * The Warlock rules as plain code: after the declared cost (Vengeance pays 1 Favor, nothing else any) the feature pays `amount` Favor
 * (Vengeance: none), rolls `amount` Patron Dice (d6, d8 from level 5) and applies the mode.
 */
function warlockRules(mode: Mode, c: CharacterSheet, amount: number, faces: number[]) {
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

describe('availability', () => {
  it.each(MODES)('%s: Favor shortage and Favor available', async (_mode, name, ruleId) => {
    for (const favor of [0, 1, 5]) {
      // Patron Dice and Favor spending are refused without Favor.
      const expected = favor < 1 ? 'Not enough Favor' : null;
      const c2 = sheet(3, favor);
      const src = source(c2, name);
      const v2 = await ruleBlocker(sheetContext(c2, { sources: sheetSources(c2).sources }), src, rule(src.automation, ruleId));
      expect(v2 ?? null, `${name} with ${favor} Favor`).toBe(expected);
    }
  });

  it('level 5 turns the Patron Die from a d6 into a d8', async () => {
    for (const level of [1, 4, 5, 9]) {
      const sides = level >= 5 ? 8 : 6;
      const c2 = sheet(level);
      const { result } = await run(c2, 'Deathless Embrace', 'action-use', 2, [1, 1]);
      const roll = result.operations.find(op => op.type === 'roll') as unknown as { roll: { roll: { dice: Array<{ sides: number }> } } };
      expect(roll.roll.roll.dice.map(die => die.sides), `level ${level}`).toEqual([sides, sides]);
    }
  });
});

describe('the staged result follows the Warlock rules', () => {
  const cases: Array<[Mode, string, number, number, number[]]> = [
    ['heal', 'three dice, two results of 4+', 3, 3, [5, 2, 4]],
    ['heal', 'no results of 4+', 2, 3, [1, 3]],
    ['heal', 'more results than marked HP', 4, 5, [6, 6, 4, 5]],
    ['ire', 'level 5 d8s', 3, 5, [7, 2, 8]],
    ['vengeance', 'two HP marked', 2, 3, [4, 3]],
    ['spendFavor', 'two Favor', 2, 3, []],
  ];
  it.each(cases)('%s (%s) at level %i... pays, rolls and reports', async (mode, _name, amount, level, faces) => {
    const entry = MODES.find(item => item[0] === mode)!;
    const hpOn = mode === 'heal' && amount === 4 ? 3 : 4;
    const expected = warlockRules(mode, sheet(level, 12, hpOn), amount, faces);
    const c2 = sheet(level, 12, hpOn);
    const { result, report } = await run(c2, entry[1], entry[2], amount, faces);
    expect(result.state.pools?.favor).toBe(expected.favor);
    expect(result.state.actors.self.tracks.hp.marked).toBe(expected.hpOn);
    // The cost line is generated ("spent N Favor"); the rest of the lines are the rule's own.
    expect(report.lines.slice(1)).toEqual(expected.lines);
    expect(report.lines[0]).toBe(spentFavor(mode === 'vengeance' ? 1 : amount));
  });

  it('heal stops at the healing floor of permanently marked HP and locked HP', async () => {
    // 4 HP marked, 3 permanently: two results of 4+ clear only 1 HP.
    const expected = warlockRules('heal', sheet(3, 12, 4, 6, 3), 2, [5, 6]);
    expect(expected.hpOn).toBe(3);
    const c = sheet(3, 12, 4, 6, 3);
    const { result, report } = await run(c, 'Deathless Embrace', 'action-use', 2, [5, 6]);
    expect(result.state.actors.self.tracks.hp.marked).toBe(3);
    expect(report.lines.at(-1)).toBe('2 results of 4+: cleared 1 HP.');
    // Locked HP (Volatile Toxins) counts the same, and with the floor reached nothing clears.
    const locked = sheet(3, 12, 4, 6, 1);
    locked.effects.push({ id: 'lock', name: 'Volatile Toxins', kind: 'debuff', until: 'rest', lockedHp: 3 } as never);
    const again = await run(locked, 'Deathless Embrace', 'action-use', 2, [5, 6]);
    expect(again.result.state.actors.self.tracks.hp.marked).toBe(4);
    expect(again.report.lines.at(-1)).toBe('2 results of 4+: cleared 0 HP.');
  });

  it('shares the uses of the source: Deathless Embrace is once per rest', async () => {
    const c = sheet(3);
    const first = await run(c, 'Deathless Embrace', 'action-use', 1, [5]);
    const used = structuredClone(c);
    used.automationState = { version: 1, sources: structuredClone(first.result.state.sources) } as never;
    const again = source(used, 'Deathless Embrace');
    const v2 = await ruleBlocker(sheetContext(used, { sources: sheetSources(used).sources }), again, rule(again.automation, 'action-use'));
    // The blocker of a spent once-per-rest use.
    expect(v2).toBe(noUsesLeftText('rest'));
  });

  it('rejects an amount outside 1..max (the dialog bounds), without paying anything', async () => {
    for (const amount of [0, 13]) {
      const c = sheet(3);
      const sources = sheetSources(c).sources;
      const ctx = { ...sheetContext(c, { sources }), interactions: { requestAmount: () => amount } };
      const result = await runRule(ctx, source(c, 'Deathless Embrace'), 'action-use');
      expect(result.status).toBe('failed');
      expect(c.resources!.favor).toBe(12);
    }
  });
});

describe('Diminish My Foes roll trigger', () => {
  const duality = (hope: number, fear: number, total: number, difficulty?: number, tags = ['action']) => ({ hope, fear, total, difficulty, tags });
  // The last column is how often the trigger is offered: after a successful action roll with Hope.
  const contexts: Array<[string, ReturnType<typeof duality>, number]> = [
    ['a Hope action roll', duality(10, 3, 15), 1],
    ['a Hope attack action roll', duality(10, 3, 15, undefined, ['attack', 'action']), 1],
    ['a Fear roll', duality(2, 3, 15), 0],
    ['a critical roll', duality(5, 5, 15), 0],
    ['a missed roll with Hope', duality(10, 3, 15, 99), 0],
    ['a met difficulty', duality(10, 3, 15, 15), 1],
    ['a Hope reaction roll', duality(10, 3, 15, undefined, ['reaction']), 0],
    ['a damage roll', duality(10, 3, 15, undefined, ['damage']), 0],
  ];
  it.each(contexts)('is offered on %s exactly when the rules allow it', async (_name, roll, offered) => {
    const damage = roll.tags.includes('damage');
    const kind = damage ? 'damage' : roll.tags.includes('reaction') ? 'reaction' : 'action';
    const c2 = sheet(3);
    const sources = sheetSources(c2).sources;
    const posted = rollEventData(rollEventContext({ kind, tags: roll.tags }), {
      total: roll.total, ...!damage && { duality: { hope: roll.hope, fear: roll.fear } }, ...roll.difficulty !== undefined && { difficulty: roll.difficulty } });
    const views = await rollTriggerViews(sheetContext(c2, { sources }), sources, posted, { actor: 'self' }, () => ({ actor: c2.name }));
    expect(views.filter(view => view.source.name === 'Diminish My Foes').length).toBe(offered);
  });

  it('pays the chosen Favor and reports the Stress the target marks', async () => {
    const c = sheet(3);
    const posted = rollEventData(rollEventContext({ kind: 'action', tags: ['action'] }), { total: 15, duality: { hope: 10, fear: 3 } });
    const { result, report } = await run(c, 'Diminish My Foes', 'trigger-use', 2, [], posted);
    expect(result.state.pools?.favor).toBe(10);
    expect(report.lines).toEqual([spentFavor(2), 'After a successful action roll with Hope, the target marks 2 Stress.']);
  });
});

// ---- the real host path ---------------------------------------------------------------------------------------------------------
// The batches the runtime produces (built by `buildBatch`, as the sheet sends them) are written to a fixture that
// `AutomationBatchI2Test` replays against the host: a batch it rejects, or a sheet it stores differently from the runtime's staged
// state, fails there. `ACTOR` stands for the character ID.
describe('batches for the host (read by AutomationBatchI2Test)', () => {
  const BATCHES = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/i2-warlock-batches.json', import.meta.url));

  async function scenario(name: string, mode: Mode, level: number, amount: number, faces: number[], hpOn = 4, permanentHp = 0) {
    const entry = MODES.find(item => item[0] === mode)!;
    const c = sheet(level, 12, hpOn, 6, permanentHp);
    const { src, before, result, sources } = await run(c, entry[1], entry[2], amount, faces);
    const request = buildBatch(before, result, { actor: 'self', actors: { self: 'ACTOR' }, source: src, sources, rule: entry[2] });
    // Only the Favor feature (the pool's owner) and the acting feature go to the host.
    const kept = c.features.filter(item => item.name === 'Favor' || item.name === entry[1]);
    const keys = new Set(kept.map(item => item.instanceId));
    const states = Object.fromEntries(Object.entries(c.automationState?.sources ?? {}).filter(([key]) => keys.has(key)));
    const start = structuredClone({ level: c.level, permanentHp: c.permanentHp, hp: c.hp, stress: c.stress, hope: c.hope, armorTrack: c.armorTrack, resources: c.resources,
      features: kept, ...c.automationState && { automationState: { ...c.automationState, sources: states } } });
    const expected = warlockRules(mode, sheet(level, 12, hpOn, 6, permanentHp), amount, faces);
    // `v1` is the pinned fixture's name for the scenario's inputs.
    return { name, source: src.key, start, request, v1: { key: `feat:${entry[1]}`, amount, faces, level, hpOn, permanentHp }, expected: { resources: { favor: expected.favor }, hpOn: expected.hpOn } };
  }

  it('pins the batches of the runtime for every Patron Dice mode, matching the Warlock rules', async () => {
    const scenarios = [
      await scenario('heal: two of three dice clear HP', 'heal', 3, 3, [5, 2, 4]),
      await scenario('heal: no result of 4+', 'heal', 3, 2, [1, 3]),
      await scenario('heal: more results than marked HP', 'heal', 3, 4, [6, 6, 4, 5], 3),
      await scenario('heal: stops at the healing floor of permanently marked HP', 'heal', 3, 2, [5, 6], 4, 3),
      await scenario('ire: level 5 d8s', 'ire', 5, 3, [7, 2, 8]),
      await scenario('vengeance: two HP marked', 'vengeance', 3, 2, [4, 3]),
      await scenario('diminish: two Favor', 'spendFavor', 3, 2, []),
    ];
    if (process.env.UPDATE_WARLOCK_FIXTURE) writeFileSync(BATCHES, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(BATCHES, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});
