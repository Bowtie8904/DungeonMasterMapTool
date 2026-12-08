// Patron dice and Favor spending (also on a roll trigger), with the level-based die, on "Test Class: Patron Path" (test catalogs): a
// Favor pool feature, a once-per-rest mending (spend N Favor, roll N dice, clear a HP per 4+), a vengeance (a fixed cost, N bounded by
// the HP track) and a hex roll trigger. `patronRules` below states the rules as plain code; the runtime's staged results must equal it.
// The report lines are the entry's own report texts, filled in. The batches the runtime builds are pinned in a fixture that
// `AutomationBatchWarlockActionsTest` replays against the host.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { syncResources } from '../daggerheart/engine';
import { buildBatch } from '../daggerheart/automation/batch';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { rollEventContext, rollEventData } from './roll-event';
import { runRule, type RuntimeSource, dieByDie } from './runtime';
import type { Automation } from './schema';
import { actionReport, rollTriggerViews, ruleBlocker } from '../daggerheart/automation/surfaces';
import { testEntry } from '../test-support/test-catalogs';
import type { CompendiumEntry } from '../daggerheart/compendium';
import { sharedText } from '../daggerheart/text-catalog';
import { noUsesLeftText } from '../daggerheart/texts';

const CLASS = testEntry<CompendiumEntry>('classes', 'test-class-patron-path-foundation');
const FEATURES = CLASS.features!.map(feature => ({ name: feature.name, automation: feature.automation as Automation }));
type Step = { type: string; id?: string; label?: string; pool?: string; text?: string; unavailable?: string };
const stepsOf = (automation: Automation) => automation.rules.flatMap(rule => rule.steps as Step[]);
/** The pool owner, its pool id and label. */
const POOL_FEATURE = FEATURES.find(feature => stepsOf(feature.automation).some(step => step.type === 'resource'))!;
const POOL_STEP = stepsOf(POOL_FEATURE.automation).find(step => step.type === 'resource')!;
const POOL = POOL_STEP.pool!;
const featureWith = (pick: (rule: Automation['rules'][number]) => boolean) => FEATURES.find(feature => feature.automation.rules.some(pick))!.name;
const MENDING = featureWith(rule => rule.steps.some(step => step.type === 'change'));
const VENGEANCE = featureWith(rule => rule.steps.some(step => step.type === 'require'));
const HEX = featureWith(rule => rule.trigger.type === 'roll');
const feature = (name: string) => FEATURES.find(item => item.name === name)!.automation;
/** The `index`th report text of a feature, with its placeholders filled. */
const reportLine = (name: string, index: number, values: Record<string, string | number>) =>
  stepsOf(feature(name)).filter(step => step.type === 'report')[index].text!.replace(/\{(\w+)\}/g, (_, key: string) => String(values[key]));
const NO_FAVOR = (stepsOf(feature(MENDING)).find(step => step.type === 'requestAmount'))!.unavailable!;

/** The generated cost line of `amount` Favor. */
const spentFavor = (amount: number) => sharedText('report.spent', { cost: sharedText('cost.part', { amount, resource: POOL_STEP.label! }) });

const rule = (automation: Automation, id: string) => automation.rules.find(item => item.id === id)!;

function sheet(level: number, favor = 12, hpOn = 4, hpSlots = 6, permanentHp = 0): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.activeWeapons = []; c.name = 'Hero';
  c.level = level;
  c.permanentHp = permanentHp; c.hp.slots = hpSlots; c.hp.on = hpOn; c.stress.on = 0; c.hope.on = 4;
  c.features = FEATURES.map(({ name, automation }) => ({ source: 'Class', name, text: '', automation: structuredClone(automation) }));
  syncResources(c);
  c.resources = { ...c.resources, [POOL]: favor };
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
  const ctx = { ...sheetContext(c, { sources }), rollDice: dieByDie(() => queue.shift() ?? 1), interactions: { requestAmount: () => amount } };
  const src = source(c, name);
  const before = structuredClone(ctx.state);
  const result = await runRule(ctx, src, ruleId, roll && { roll });
  if (result.status !== 'completed') throw new Error(JSON.stringify(result));
  const found = src.automation.rules.find(item => item.id === ruleId)!;
  const report = actionReport(ctx, src, found, result, { actor: c.name });
  return { ctx, src, before, result, sources, report, rule: found };
}

type Mode = 'heal' | 'vengeance';
const MODES: Array<[Mode, string, string]> = [['heal', MENDING, 'action-use'], ['vengeance', VENGEANCE, 'action-use']];

/**
 * The rules as plain code: after the declared cost (vengeance pays 1 Favor, mending none) the feature pays `amount` Favor
 * (vengeance: none), rolls `amount` dice (d6, d8 from level 5) and applies the mode.
 */
function patronRules(mode: Mode, c: CharacterSheet, amount: number, faces: number[]) {
  const vengeance = mode === 'vengeance';
  const name = vengeance ? VENGEANCE : MENDING;
  const max = vengeance ? c.hp.slots : c.resources![POOL];
  if (!Number.isInteger(amount) || amount < 1 || amount > max) throw new Error(`Enter a whole number from 1 to ${max}`);
  const favor = c.resources![POOL] - (vengeance ? 1 : amount);
  let hpOn = c.hp.on;
  const sides = c.level >= 5 ? 8 : 6;
  const dice = faces.slice(0, amount);
  const lines = [reportLine(name, 0, { amount, sides, faces: dice.join(', ') })];
  const hits = dice.filter(n => n >= 4).length;
  if (mode === 'heal') {
    const cleared = Math.max(0, Math.min(hits, hpOn - Math.min(c.hp.slots, c.permanentHp ?? 0)));
    hpOn -= cleared;
    lines.push(reportLine(name, 1, { hits, cleared }));
  } else lines.push(reportLine(name, 1, { amount, hits }));
  return { favor, hpOn, lines };
}

describe('availability', () => {
  it.each(MODES)('%s: Favor shortage and Favor available', async (_mode, name, ruleId) => {
    for (const favor of [0, 1, 5]) {
      // Patron dice are refused without Favor.
      const expected = favor < 1 ? NO_FAVOR : null;
      const c2 = sheet(3, favor);
      const src = source(c2, name);
      const v2 = await ruleBlocker(sheetContext(c2, { sources: sheetSources(c2).sources }), src, rule(src.automation, ruleId));
      expect(v2 ?? null, `${name} with ${favor} Favor`).toBe(expected);
    }
  });

  it('level 5 turns the die from a d6 into a d8', async () => {
    for (const level of [1, 4, 5, 9]) {
      const sides = level >= 5 ? 8 : 6;
      const c2 = sheet(level);
      const { result } = await run(c2, MENDING, 'action-use', 2, [1, 1]);
      const roll = result.operations.find(op => op.type === 'roll') as unknown as { roll: { roll: { dice: Array<{ sides: number }> } } };
      expect(roll.roll.roll.dice.map(die => die.sides), `level ${level}`).toEqual([sides, sides]);
    }
  });
});

describe('the staged result follows the rules', () => {
  const cases: Array<[Mode, string, number, number, number[]]> = [
    ['heal', 'three dice, two results of 4+', 3, 3, [5, 2, 4]],
    ['heal', 'more results than marked HP', 4, 5, [6, 6, 4, 5]],
    ['vengeance', 'two HP marked', 2, 3, [4, 3]],
  ];
  it.each(cases)('%s (%s) at level %i... pays, rolls and reports', async (mode, _name, amount, level, faces) => {
    const entry = MODES.find(item => item[0] === mode)!;
    const hpOn = mode === 'heal' && amount === 4 ? 3 : 4;
    const expected = patronRules(mode, sheet(level, 12, hpOn), amount, faces);
    const c2 = sheet(level, 12, hpOn);
    const { result, report } = await run(c2, entry[1], entry[2], amount, faces);
    expect(result.state.pools?.[POOL]).toBe(expected.favor);
    expect(result.state.actors.self.tracks.hp.marked).toBe(expected.hpOn);
    // The cost line is generated ("spent N Favor"); the rest of the lines are the rule's own.
    expect(report.lines.slice(1)).toEqual(expected.lines);
    expect(report.lines[0]).toBe(spentFavor(mode === 'vengeance' ? 1 : amount));
  });

  it('heal stops at the healing floor of permanently marked HP and locked HP', async () => {
    // 4 HP marked, 3 permanently: two results of 4+ clear only 1 HP.
    const expected = patronRules('heal', sheet(3, 12, 4, 6, 3), 2, [5, 6]);
    expect(expected.hpOn).toBe(3);
    const c = sheet(3, 12, 4, 6, 3);
    const { result, report } = await run(c, MENDING, 'action-use', 2, [5, 6]);
    expect(result.state.actors.self.tracks.hp.marked).toBe(3);
    expect(report.lines.at(-1)).toBe(reportLine(MENDING, 1, { hits: 2, cleared: 1 }));
    // Locked HP counts the same, and with the floor reached nothing clears.
    const locked = sheet(3, 12, 4, 6, 1);
    locked.effects.push({ id: 'lock', name: 'Test Lock', kind: 'debuff', until: 'rest', lockedHp: 3 } as never);
    const again = await run(locked, MENDING, 'action-use', 2, [5, 6]);
    expect(again.result.state.actors.self.tracks.hp.marked).toBe(4);
    expect(again.report.lines.at(-1)).toBe(reportLine(MENDING, 1, { hits: 2, cleared: 0 }));
  });

  it('shares the uses of the source: the mending is once per rest', async () => {
    const c = sheet(3);
    const first = await run(c, MENDING, 'action-use', 1, [5]);
    const used = structuredClone(c);
    used.automationState = { version: 1, sources: structuredClone(first.result.state.sources) } as never;
    const again = source(used, MENDING);
    const v2 = await ruleBlocker(sheetContext(used, { sources: sheetSources(used).sources }), again, rule(again.automation, 'action-use'));
    // The blocker of a spent once-per-rest use.
    expect(v2).toBe(noUsesLeftText('rest'));
  });

  it('rejects an amount outside 1..max (the dialog bounds), without paying anything', async () => {
    for (const amount of [0, 13]) {
      const c = sheet(3);
      const sources = sheetSources(c).sources;
      const ctx = { ...sheetContext(c, { sources }), interactions: { requestAmount: () => amount } };
      const result = await runRule(ctx, source(c, MENDING), 'action-use');
      expect(result.status).toBe('failed');
      expect(c.resources![POOL]).toBe(12);
    }
  });
});

describe('the hex roll trigger', () => {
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
    expect(views.filter(view => view.source.name === HEX).length).toBe(offered);
  });

  it('pays the chosen Favor and reports the Stress the target marks', async () => {
    const c = sheet(3);
    const posted = rollEventData(rollEventContext({ kind: 'action', tags: ['action'] }), { total: 15, duality: { hope: 10, fear: 3 } });
    const { result, report } = await run(c, HEX, 'trigger-use', 2, [], posted);
    expect(result.state.pools?.[POOL]).toBe(10);
    expect(report.lines).toEqual([spentFavor(2), reportLine(HEX, 0, { amount: 2 })]);
  });
});

// ---- the real host path ---------------------------------------------------------------------------------------------------------
// The batches the runtime produces (built by `buildBatch`, as the sheet sends them) are written to a fixture that
// `AutomationBatchWarlockActionsTest` replays against the host: a batch it rejects, or a sheet it stores differently from the
// runtime's staged state, fails there. `ACTOR` stands for the character ID.
describe('batches for the host (read by AutomationBatchWarlockActionsTest)', () => {
  const BATCHES = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/warlock-patron-dice-batches.json', import.meta.url));

  async function scenario(name: string, mode: Mode, level: number, amount: number, faces: number[], hpOn = 4, permanentHp = 0) {
    const entry = MODES.find(item => item[0] === mode)!;
    const c = sheet(level, 12, hpOn, 6, permanentHp);
    const { src, before, result, sources } = await run(c, entry[1], entry[2], amount, faces);
    const request = buildBatch(before, result, { actor: 'self', actors: { self: 'ACTOR' }, source: src, sources, rule: entry[2] });
    // Only the Favor feature (the pool's owner) and the acting feature go to the host.
    const kept = c.features.filter(item => item.name === POOL_FEATURE.name || item.name === entry[1]);
    const keys = new Set(kept.map(item => item.instanceId));
    const states = Object.fromEntries(Object.entries(c.automationState?.sources ?? {}).filter(([key]) => keys.has(key)));
    const start = structuredClone({ level: c.level, permanentHp: c.permanentHp, hp: c.hp, stress: c.stress, hope: c.hope, armorTrack: c.armorTrack, resources: c.resources,
      features: kept, ...c.automationState && { automationState: { ...c.automationState, sources: states } } });
    const expected = patronRules(mode, sheet(level, 12, hpOn, 6, permanentHp), amount, faces);
    // `inputs` names the scenario's acting feature and choices.
    return { name, source: src.key, start, request, inputs: { feature: entry[1], amount, faces, level, hpOn, permanentHp }, expected: { resources: { [POOL]: expected.favor }, hpOn: expected.hpOn } };
  }

  it('pins the batches of the runtime for every patron dice mode, matching the rules', async () => {
    // The first scenario must spend 3 Favor: AutomationBatchWarlockActionsTest refuses it with 2 Favor held.
    const scenarios = [
      await scenario('mending: two of three dice clear HP', 'heal', 3, 3, [5, 2, 4]),
      await scenario('mending: more results than marked HP', 'heal', 3, 4, [6, 6, 4, 5], 3),
      await scenario('mending: stops at the healing floor of permanently marked HP', 'heal', 3, 2, [5, 6], 4, 3),
      await scenario('mending: level 5 d8s', 'heal', 5, 3, [7, 2, 8]),
      await scenario('vengeance: two HP marked', 'vengeance', 3, 2, [4, 3]),
    ];
    if (process.env.UPDATE_WARLOCK_FIXTURE) writeFileSync(BATCHES, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(BATCHES, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});
