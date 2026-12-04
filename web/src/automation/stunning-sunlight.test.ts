// Splendor's Stunning Sunlight, with primitives and no handler: a roll trigger that asks for Hope, spends it, rolls both damage
// results and reports them. `hostResult` restates the expected result of the Online Play host. The batches the runtime builds
// are pinned in `k3-sunlight-batches.json`, which `AutomationBatchK3Test` replays against the host. The card's automation is a
// frozen fixture (test-support/fixtures/automation/stunning-sunlight.json) because the pinned batches carry it verbatim.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { liveCatalog } from '../test-support/catalog-fixtures';
import { prepareBorrowedCard } from '../daggerheart/copycat';
import { buildBatch } from '../daggerheart/automation/batch';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { rollEventContext, rollEventData } from './roll-event';
import { runRule, type RuntimeSource } from './runtime';
import type { Automation } from './schema';
import { actionReport, rollTriggerViews, ruleBlocker } from '../daggerheart/automation/surfaces';
import FIXTURES from '../test-support/fixtures/automation/stunning-sunlight.json';

type Entry = { id: string; name: string; level: number; cardType: string; recall: number; text?: string };
const cards = liveCatalog<{ entries: Entry[] }>('domain-cards').entries;
const NAME = 'Stunning Sunlight';
const card = () => cards.find(item => item.name === NAME)!;
const automation = (): Automation => structuredClone(FIXTURES[NAME]) as unknown as Automation;

function sheet(hope = 6): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.activeWeapons = []; c.name = 'Hero';
  const entry = card();
  c.loadout = [{ name: entry.name, domain: 'Splendor', level: entry.level, type: entry.cardType as 'Spell', recall: entry.recall, text: entry.text ?? '',
    automation: automation() as never }];
  c.hope.on = hope;
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const source = (c: CharacterSheet): RuntimeSource => {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  return sources.find(item => item.name === NAME)!;
};

const posted = (tags: string[], total = 15, hope = 10, fear = 3, difficulty?: number) =>
  rollEventData(rollEventContext({ kind: 'action', tags }), { total, duality: { hope, fear }, ...difficulty !== undefined && { difficulty } });
const SPELLCAST = ['action', 'spellcast', `card:${NAME}`];

async function run(c: CharacterSheet, amount: number, faces: number[], roll = posted(SPELLCAST)) {
  const queue = [...faces];
  const sources = sheetSources(c).sources;
  const ctx = { ...sheetContext(c, { sources }), rollDie: () => queue.shift() ?? 1, interactions: { requestAmount: () => amount } };
  const src = source(c);
  const before = structuredClone(ctx.state);
  const result = await runRule(ctx, src, 'trigger-damage', { roll });
  if (result.status !== 'completed') throw new Error(JSON.stringify(result));
  const found = src.automation.rules.find(item => item.id === 'trigger-damage')!;
  return { ctx, src, before, result, sources, report: actionReport(ctx, src, found, result, { actor: c.name }), rule: found };
}

/** The expected host result, restated: pay the Hope, then report both damage results. */
function hostResult(c: CharacterSheet, amount: number, faces: number[]) {
  if (!Number.isInteger(amount) || amount < 1) throw new Error('Choose a positive amount of Hope.');
  if (amount > c.hope.on) throw new Error('Not enough Hope');
  const success = faces.slice(0, 3), failure = faces.slice(3, 7);
  const sum = (list: number[]) => list.reduce((a, b) => a + b, 0);
  return { hope: c.hope.on - amount, lines: [
    `Successful reaction: 3d20+3 [${success.join(', ')}] + 3 = ${sum(success) + 3} magic damage.`,
    `Failed reaction: 4d20+5 [${failure.join(', ')}] + 5 = ${sum(failure) + 5} magic damage; temporarily Stunned.`] };
}

describe('Stunning Sunlight in the maintained catalog', () => {
  it('asks for an amount of Hope, spends it, rolls twice and reports both results', () => {
    const live = liveCatalog<{ entries: Array<{ name: string; automation: Automation }> }>('domain-cards').entries.find(item => item.name === NAME)!.automation;
    const rule = live.rules.find(item => item.id === 'trigger-damage')!;
    expect(rule.trigger).toMatchObject({ type: 'roll', phase: 'after', on: 'source:card:Stunning Sunlight', audience: 'self', section: 'result' });
    expect(rule.steps.map(step => step.type)).toEqual(['requestAmount', 'spend', 'report', 'roll', 'roll', 'forEach', 'forEach', 'report', 'report']);
    expect(rule.steps[0]).toMatchObject({ type: 'requestAmount', min: 1, max: { expr: 'actor.tracks.hope.current' }, as: 'amount', unavailable: 'Not enough Hope' });
    expect(rule.steps[1]).toEqual({ type: 'spend', resource: { track: 'hope' }, amount: { expr: 'results.amount' } });
    // It requires its own card's Spellcast roll that is not a reaction, and a met difficulty when one is known.
    expect(JSON.stringify(rule.condition)).toContain('contains(event.roll.tags, \\"spellcast\\") && !contains(event.roll.tags, \\"reaction\\")');
    expect(JSON.stringify(rule.condition)).toContain('event.roll.successKnown');
  });
});

describe('Stunning Sunlight availability', () => {
  // The last column is whether it is offered: the card's own Spellcast roll without a reaction tag, and a met difficulty when one is known.
  const contexts: Array<[string, string[], number, number, number, number | undefined, boolean]> = [
    ['a Spellcast roll of the card with Hope', SPELLCAST, 15, 10, 3, undefined, true],
    ['a critical Spellcast roll', SPELLCAST, 15, 5, 5, undefined, true],
    ['a Spellcast roll with Fear', SPELLCAST, 15, 2, 3, undefined, true],
    ['a Spellcast roll that met its difficulty', SPELLCAST, 15, 10, 3, 15, true],
    ['a Spellcast roll that missed its difficulty', SPELLCAST, 15, 10, 3, 16, false],
    ['a Spellcast reaction roll of the card', [...SPELLCAST, 'reaction'], 15, 10, 3, undefined, false],
    ['a roll of another card', ['action', 'spellcast', 'card:Healing Hands'], 15, 10, 3, undefined, false],
    ['a plain action roll', ['action'], 15, 10, 3, undefined, false],
  ];
  it.each(contexts)('is offered on %s exactly when expected', async (_name, tags, total, hope, fear, difficulty, offered) => {
    const c = sheet();
    const sources = sheetSources(c).sources;
    const views = await rollTriggerViews(sheetContext(c, { sources }), sources, posted(tags, total, hope, fear, difficulty), { actor: 'self' }, () => ({ actor: c.name }));
    expect(views.some(view => view.source.name === NAME), 'offered').toBe(offered);
  });

  it('is unavailable without Hope, where no amount is valid', async () => {
    const c = sheet(0);
    const src = source(c);
    const found = src.automation.rules.find(item => item.id === 'trigger-damage')!;
    const blocker = await ruleBlocker(sheetContext(c, { sources: sheetSources(c).sources }), src, found, { roll: posted(SPELLCAST) });
    expect(blocker).toBe('Not enough Hope');
  });
});

describe('Stunning Sunlight result: the staged result equals the host result', () => {
  const cases: Array<[string, number, number[]]> = [
    ['one Hope', 1, [20, 1, 7, 3, 4, 5, 6]],
    ['all six Hope', 6, [1, 1, 1, 1, 1, 1, 1]],
    ['three Hope', 3, [12, 18, 9, 20, 20, 20, 20]],
  ];
  it.each(cases)('%s: pays the Hope and reports both damage results', async (_name, amount, faces) => {
    const expected = hostResult(sheet(), amount, faces);
    const { result, report } = await run(sheet(), amount, faces);
    expect(result.state.actors.self.tracks.hope.current).toBe(expected.hope);
    // The cost line is generated ("spent N Hope"); the rest are the rule's.
    expect(report.lines[0]).toBe(`spent ${amount} Hope`);
    expect(report.lines[1]).toBe('That many targets make a Reaction Roll (14).');
    expect(report.lines.slice(2)).toEqual(expected.lines);
    const rolls = result.operations.filter(op => op.type === 'roll') as unknown as Array<{ roll: { roll: { dice: Array<{ sides: number }> } } }>;
    expect(rolls.map(op => op.roll.roll.dice.length)).toEqual([3, 4]);
    expect(rolls.flatMap(op => op.roll.roll.dice.map(die => die.sides))).toEqual([20, 20, 20, 20, 20, 20, 20]);
  });

  it('refuses an amount outside 1..Hope (the dialog bounds), without paying anything', async () => {
    for (const amount of [0, 7]) {
      const c = sheet();
      const sources = sheetSources(c).sources;
      const ctx = { ...sheetContext(c, { sources }), interactions: { requestAmount: () => amount } };
      const result = await runRule(ctx, source(c), 'trigger-damage', { roll: posted(SPELLCAST) });
      expect(result.status).toBe('failed');
      expect(c.hope.on).toBe(6);
    }
  });
});

// ---- the real host path ---------------------------------------------------------------------------------------------------------
// The batches the runtime produces (built by `buildBatch`, as the sheet sends them) are written to a fixture that
// `AutomationBatchK3Test` replays against the host. `ACTOR` is the character ID.
describe('Stunning Sunlight batches for the host (read by AutomationBatchK3Test)', () => {
  const BATCHES = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/k3-sunlight-batches.json', import.meta.url));

  async function scenario(name: string, hope: number, amount: number, faces: number[]) {
    const c = sheet(hope);
    const { src, before, result, sources } = await run(c, amount, faces);
    const request = buildBatch(before, result, { actor: 'self', actors: { self: 'ACTOR' }, source: src, sources, rule: 'trigger-damage' });
    const kept = c.loadout.filter(card => card.name === NAME);
    const keys = new Set(kept.map(item => item.instanceId));
    const states = Object.fromEntries(Object.entries(c.automationState?.sources ?? {}).filter(([key]) => keys.has(key)));
    const start = structuredClone({ level: c.level, hp: c.hp, stress: c.stress, hope: c.hope, armorTrack: c.armorTrack, loadout: kept,
      ...c.automationState && { automationState: { ...c.automationState, sources: states } } });
    return { name, source: src.key, start, request, v1: { amount, hope }, expected: { hopeOn: hostResult(sheet(hope), amount, faces).hope, faces } };
  }

  it('pins the batches of the runtime, matching the host result', async () => {
    const scenarios = [
      await scenario('one Hope of six', 6, 1, [20, 1, 7, 3, 4, 5, 6]),
      await scenario('all Hope', 4, 4, [1, 2, 3, 4, 5, 6, 7]),
    ];
    if (process.env.UPDATE_SUNLIGHT_FIXTURE) writeFileSync(BATCHES, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(BATCHES, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});

describe('Copycat-borrowed Stunning Sunlight', () => {
  /** A Copycat row holding the borrowed card, as the host stores it (`CopycatCards.prepare`). */
  function copycatSheet(): CharacterSheet {
    const c = sheet();
    const borrowed = prepareBorrowedCard(structuredClone(c.loadout[0]) as never);
    c.loadout = [{ name: 'Copycat', domain: 'Grace', level: 9, type: 'Spell', recall: 3, text: '', instanceId: 'c1', automation: { rules: [] } as never,
      borrowedCard: { sourceActorId: 'lender', sourceActorName: 'Lena', card: borrowed } } as never];
    c.hope.on = 6;
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }
  // The Spellcast roll of a borrowed card is tagged `card:Copycat/<name>` (roll-source.ts).
  const BORROWED = ['action', 'spellcast', `card:Copycat/${NAME}`];

  it('is offered on the borrowed card\'s Spellcast roll and runs the rule', async () => {
    const c = copycatSheet();
    const sources = sheetSources(c).sources;
    const views = await rollTriggerViews(sheetContext(c, { sources }), sources, posted(BORROWED), { actor: 'self' }, () => ({ actor: c.name }));
    expect(views.some(view => view.source.name === NAME)).toBe(true);
    const queue = [20, 1, 7, 3, 4, 5, 6];
    const ctx = { ...sheetContext(c, { sources }), rollDie: () => queue.shift() ?? 1, interactions: { requestAmount: () => 2 } };
    const src = sources.find(item => item.name === NAME)!;
    const result = await runRule(ctx, src, 'trigger-damage', { roll: posted(BORROWED) });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(result.state.actors.self.tracks.hope.current).toBe(4);
  });

  it('is not offered on a Spellcast reaction of the borrowed card', async () => {
    const c = copycatSheet();
    const sources = sheetSources(c).sources;
    const views = await rollTriggerViews(sheetContext(c, { sources }), sources, posted([...BORROWED, 'reaction']), { actor: 'self' }, () => ({ actor: c.name }));
    expect(views.some(view => view.source.name === NAME)).toBe(false);
  });
});

