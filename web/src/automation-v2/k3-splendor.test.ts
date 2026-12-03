// Task K3: Splendor's `splendorAction`. Only `sunlight` (Stunning Sunlight) converts, with primitives and no handler: a roll trigger
// that asks for Hope, spends it, rolls both damage results and reports them. v1 resolves it on the Online Play host
// (`OnlineSessionServer.resolveSplendorAction`, covered by `OnlineSessionServerTest.splendorSunlightV1HostRollsBothDamageCases...`,
// which also checks v1's result against this file's fixture); the browser's v1 side is `availableRollTriggers`. `v1Host` restates
// the host's code. The batches the v2 runtime builds are pinned in `k3-sunlight-batches.json`, which `AutomationBatchK3Test`
// replays against the host. Every other kind has a named blocker (last describe).
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { availableRollTriggers, type Automation as V1Automation } from '../daggerheart/engine';
import { v1Catalog, v1CatalogText } from '../catalog-fixtures';
import { prepareBorrowedCard } from '../daggerheart/copycat';
import { buildBatch } from './batch';
import { loadCatalogSources } from './catalog';
import { convertV1Automation } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { sheetContext, sheetSources } from './dispatch';
import { rollEventContext, rollEventData } from './roll-event';
import { runRule, type RuntimeSource } from './runtime';
import type { Automation } from './schema';
import { actionReport, rollTriggerViews, ruleBlocker } from './surfaces';

type Entry = { id: string; name: string; level: number; cardType: string; recall: number; text?: string; automation?: V1Automation };
const cards = v1Catalog<{ entries: Entry[] }>('domain-cards').entries;
const NAME = 'Stunning Sunlight';
const v1Card = (name = NAME) => cards.find(card => card.name === name)!;
const convert = (automation: unknown): Automation => convertV1Automation(structuredClone(automation), 'domain-cards', '/automation');
const reason = (fn: () => unknown): string => {
  try { fn(); } catch (error) {
    if (error instanceof CatalogValidationError) return error.diagnostics.map(item => `${item.code} ${item.path}: ${item.message}`).join('\n');
    throw error;
  }
  return '';
};

function sheet(version: 1 | 2, hope = 6): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.activeWeapons = []; c.name = 'Hero';
  const card = v1Card();
  c.loadout = [{ name: card.name, domain: 'Splendor', level: card.level, type: card.cardType as 'Spell', recall: card.recall, text: card.text ?? '',
    automation: (version === 1 ? structuredClone(card.automation) : convert(card.automation)) as never }];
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

/** `OnlineSessionServer.resolveSplendorAction` for `sunlight`, restated: pay the Hope, then report both damage results. */
function v1Host(c: CharacterSheet, amount: number, faces: number[]) {
  if (!Number.isInteger(amount) || amount < 1) throw new Error('Choose a positive amount of Hope.');
  if (amount > c.hope.on) throw new Error('Not enough Hope');
  const success = faces.slice(0, 3), failure = faces.slice(3, 7);
  const sum = (list: number[]) => list.reduce((a, b) => a + b, 0);
  return { hope: c.hope.on - amount, lines: [
    `Successful reaction: 3d20+3 [${success.join(', ')}] + 3 = ${sum(success) + 3} magic damage.`,
    `Failed reaction: 4d20+5 [${failure.join(', ')}] + 5 = ${sum(failure) + 5} magic damage; temporarily Stunned.`] };
}

describe('K3 conversion', () => {
  it('converts Stunning Sunlight into an amount of Hope, a Hope spend, two rolls and their reports', () => {
    const converted = convert(v1Card().automation);
    const rule = converted.rules.find(item => item.id === 'trigger-damage')!;
    expect(rule.trigger).toMatchObject({ type: 'roll', phase: 'after', on: 'source:card:Stunning Sunlight', audience: 'self', section: 'result' });
    expect(rule.steps.map(step => step.type)).toEqual(['requestAmount', 'spend', 'report', 'roll', 'roll', 'forEach', 'forEach', 'report', 'report']);
    expect(rule.steps[0]).toMatchObject({ type: 'requestAmount', min: 1, max: { expr: 'actor.tracks.hope.current' }, as: 'amount', unavailable: 'Not enough Hope' });
    expect(rule.steps[1]).toEqual({ type: 'spend', resource: { track: 'hope' }, amount: { expr: 'results.amount' } });
    // v1 requires its own card's Spellcast roll that is not a reaction, and a met difficulty when one is known.
    expect(JSON.stringify(rule.condition)).toContain('contains(event.roll.tags, \\"spellcast\\") && !contains(event.roll.tags, \\"reaction\\")');
    expect(JSON.stringify(rule.condition)).toContain('event.roll.successKnown');
  });

  it('keeps the other Splendor entries on v1, naming the blocker, and attributes them to K', () => {
    const { legacy } = loadCatalogSources(v1CatalogText('domain-cards'));
    const held = legacy.filter(item => /splendorAction/.test(JSON.stringify(item.automation)));
    // Task K7 converts Healing Hands, Second Wind and Salvation Beam (host-linked actor data, k7-host-linked-actors.test.ts), K8
    // Resurrection (k8-host-linked-workflows.test.ts).
    expect(held.map(item => item.name).sort()).toEqual(['Invigoration', 'Zone of Protection']);
    for (const item of held) {
      expect(item.owners, item.name).toContain('K');
    }
  });

  const trigger = (extra: Record<string, unknown>) => ({ conditionalRollTriggers: [{ id: 'damage', label: 'S', on: 'card:S', hostOwned: true, splendorAction: 'sunlight', ...extra }] });
  it.each([
    ['a cost (v1\'s host ignores it)', trigger({ cost: { hope: 1 } }), '/conditionalRollTriggers/0/cost'],
    ['steps (v1\'s host ignores them)', trigger({ steps: [] }), '/conditionalRollTriggers/0/steps'],
    ['a trigger without hostOwned', trigger({ hostOwned: undefined }), '/conditionalRollTriggers/0/hostOwned'],
    ['an unknown kind', trigger({ splendorAction: 'smite' }), '/conditionalRollTriggers/0/splendorAction'],
    ['sunlight on a sheet action (v1 resolves it only after a roll)', { actions: [{ id: 'a', label: 'A', hostOwned: true, splendorAction: 'sunlight' }] }, '/actions/0/splendorAction'],
    ['a roll option', { rollOptions: [{ id: 'o', label: 'O', roll: 'action', splendorAction: 'sunlight' }] }, '/rollOptions/0/splendorAction'],
  ])('rejects %s at the original path', (_name, input, path) => {
    expect(reason(() => convert(input))).toContain(path);
  });

  it('lists splendorAction among the fields after which v1 never sends an action roll', () => {
    const input = { actions: [{ id: 'a', label: 'A', hostOwned: true, splendorAction: 'secondWind', sendRoll: { dice: '1d6', label: 'x' } }] };
    expect(reason(() => convert(input))).toMatch(/splendorAction|sendRoll/);
  });
});

describe('K3 browser parity: availability', () => {
  const contexts: Array<[string, string[], number, number, number, number?]> = [
    ['a Spellcast roll of the card with Hope', SPELLCAST, 15, 10, 3],
    ['a critical Spellcast roll', SPELLCAST, 15, 5, 5],
    ['a Spellcast roll with Fear', SPELLCAST, 15, 2, 3],
    ['a Spellcast roll that met its difficulty', SPELLCAST, 15, 10, 3, 15],
    ['a Spellcast roll that missed its difficulty', SPELLCAST, 15, 10, 3, 16],
    ['a Spellcast reaction roll of the card', [...SPELLCAST, 'reaction'], 15, 10, 3],
    ['a roll of another card', ['action', 'spellcast', 'card:Healing Hands'], 15, 10, 3],
    ['a plain action roll', ['action'], 15, 10, 3],
  ];
  it.each(contexts)('is offered on %s exactly when v1 offers it', async (_name, tags, total, hope, fear, difficulty) => {
    // v1's host also requires a Spellcast tag and no reaction tag for the card's roll; its sheet lists a trigger by the roll's source.
    const hostAccepts = tags.includes('spellcast') && !tags.includes('reaction') && tags.includes(`card:${NAME}`);
    const v1Listed = availableRollTriggers(sheet(1), { source: tags.join(','), hope, fear, total, ...difficulty !== undefined && { difficulty } })
      .filter(item => item.source === NAME).length > 0;
    const c = sheet(2);
    const sources = sheetSources(c).sources;
    const views = await rollTriggerViews(sheetContext(c, { sources }), sources, posted(tags, total, hope, fear, difficulty), { actor: 'self' }, () => ({ actor: c.name }));
    expect(views.some(view => view.source.name === NAME), 'offered by v2').toBe(v1Listed && hostAccepts);
  });

  it('is unavailable without Hope, where v1\'s dialog has no valid amount', async () => {
    const c = sheet(2, 0);
    const src = source(c);
    const found = src.automation.rules.find(item => item.id === 'trigger-damage')!;
    const blocker = await ruleBlocker(sheetContext(c, { sources: sheetSources(c).sources }), src, found, { roll: posted(SPELLCAST) });
    expect(blocker).toBe('Not enough Hope');
  });
});

describe('K3 host parity: the staged result equals v1\'s host result', () => {
  const cases: Array<[string, number, number[]]> = [
    ['one Hope', 1, [20, 1, 7, 3, 4, 5, 6]],
    ['all six Hope', 6, [1, 1, 1, 1, 1, 1, 1]],
    ['three Hope', 3, [12, 18, 9, 20, 20, 20, 20]],
  ];
  it.each(cases)('%s: pays the Hope and reports both damage results like v1', async (_name, amount, faces) => {
    const v1 = v1Host(sheet(1), amount, faces);
    const { result, report } = await run(sheet(2), amount, faces);
    expect(result.state.actors.self.tracks.hope.current).toBe(v1.hope);
    // The cost line is generated ("spent N Hope", v1: "Spent N Hope: that many targets make a Reaction Roll (14)."); the rest are the rule's.
    expect(report.lines[0]).toBe(`spent ${amount} Hope`);
    expect(report.lines[1]).toBe('That many targets make a Reaction Roll (14).');
    expect(report.lines.slice(2)).toEqual(v1.lines);
    const rolls = result.operations.filter(op => op.type === 'roll') as unknown as Array<{ roll: { roll: { dice: Array<{ sides: number }> } } }>;
    expect(rolls.map(op => op.roll.roll.dice.length)).toEqual([3, 4]);
    expect(rolls.flatMap(op => op.roll.roll.dice.map(die => die.sides))).toEqual([20, 20, 20, 20, 20, 20, 20]);
  });

  it('refuses an amount outside 1..Hope like v1 (the dialog bounds), without paying anything', async () => {
    for (const amount of [0, 7]) {
      const c = sheet(2);
      const sources = sheetSources(c).sources;
      const ctx = { ...sheetContext(c, { sources }), interactions: { requestAmount: () => amount } };
      const result = await runRule(ctx, source(c), 'trigger-damage', { roll: posted(SPELLCAST) });
      expect(result.status).toBe('failed');
      expect(c.hope.on).toBe(6);
    }
  });
});

// ---- the real host path ---------------------------------------------------------------------------------------------------------
// The batches the v2 runtime produces (built by `buildBatch`, as the sheet sends them) are written to a fixture that
// `AutomationBatchK3Test` replays against the host (and `OnlineSessionServerTest` runs v1's real host on). `ACTOR` is the character ID.
describe('K3 batches for the host (read by AutomationBatchK3Test)', () => {
  const BATCHES = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/k3-sunlight-batches.json', import.meta.url));

  async function scenario(name: string, hope: number, amount: number, faces: number[]) {
    const c = sheet(2, hope);
    const { src, before, result, sources } = await run(c, amount, faces);
    const request = buildBatch(before, result, { actor: 'self', actors: { self: 'ACTOR' }, source: src, sources, rule: 'trigger-damage' });
    const kept = c.loadout.filter(card => card.name === NAME);
    const keys = new Set(kept.map(item => item.instanceId));
    const states = Object.fromEntries(Object.entries(c.automationState?.sources ?? {}).filter(([key]) => keys.has(key)));
    const start = structuredClone({ level: c.level, hp: c.hp, stress: c.stress, hope: c.hope, armorTrack: c.armorTrack, loadout: kept,
      ...c.automationState && { automationState: { ...c.automationState, sources: states } } });
    return { name, source: src.key, start, request, v1: { amount, hope }, expected: { hopeOn: v1Host(sheet(1, hope), amount, faces).hope, faces } };
  }

  it('pins the batches of the runtime, matching v1\'s host result', async () => {
    const scenarios = [
      await scenario('one Hope of six', 6, 1, [20, 1, 7, 3, 4, 5, 6]),
      await scenario('all Hope', 4, 4, [1, 2, 3, 4, 5, 6, 7]),
    ];
    if (process.env.UPDATE_K3_FIXTURE) writeFileSync(BATCHES, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(BATCHES, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});

describe('K3 Copycat-borrowed Stunning Sunlight', () => {
  /** A Copycat row holding the borrowed card, as the host stores it (`CopycatCards.prepare`). */
  function copycatSheet(): CharacterSheet {
    const c = sheet(2);
    const borrowed = prepareBorrowedCard(structuredClone(c.loadout[0]) as never);
    c.loadout = [{ name: 'Copycat', domain: 'Grace', level: 9, type: 'Spell', recall: 3, text: '', instanceId: 'c1', automation: { rules: [] } as never,
      borrowedCard: { sourceActorId: 'lender', sourceActorName: 'Lena', card: borrowed } } as never];
    c.hope.on = 6;
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }
  // v1 tags the Spellcast roll of a borrowed card with `card:Copycat/<name>` (roll-source.ts), and its host accepted that key.
  const BORROWED = ['action', 'spellcast', `card:Copycat/${NAME}`];

  it('is offered on the borrowed card\'s Spellcast roll and runs the v2 rule', async () => {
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

describe('K3 named blockers', () => {
  it.each([
    // Task K7: the healing kinds convert (k7-host-linked-actors.test.ts); Invigoration still needs a cross-actor use restore.
    ['invigoration', /cross-actor use restore/],
    ['zone', /hasSourceEffect/],
    // Task K8: Resurrection converts (k8-host-linked-workflows.test.ts).
  ])('%s is rejected with the v1-splendor code and its blocker', (kind, blocker) => {
    const message = reason(() => convert({ conditionalRollTriggers: [{ id: 't', label: 'T', on: 'card:T', hostOwned: true, splendorAction: kind }] }));
    expect(message).toContain('v1-splendor');
    expect(message).toMatch(blocker);
  });
});
