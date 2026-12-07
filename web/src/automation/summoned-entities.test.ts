// Generic entities and summons: the `entityPool` declarations, `summonEntities` step and `entities.summoned` rules run on sheets of
// "Test Summon Entities Class" and its subclass "Manifest Path" (test catalogs): four circles grouped up to the level, the fourth holding
// one, a Stress cost, and an `entities.summoned` rule that gains extra dice on the fourth circle's entity. The shown texts come from the
// entries and the texts in use. The batches the runtime builds are pinned in `summoned-entities-batches.json`, which `AutomationBatchSummonTest`
// replays against the host. A reuse fixture ("Beast Caller") shows a differently named feature using the primitives with its own
// resource, names and limits.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { emptyCharacter, type CharacterSheet, type Feature } from '../daggerheart/data';
import { syncDerived } from '../daggerheart/engine';
import { buildRequestBatch } from '../daggerheart/automation/batch';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { CANCELLED, runRule, summonPools, summonProblem, type RuntimeSource, type SummonRequest } from './runtime';
import type { Automation, Rule } from './schema';
import { actionReport, commitRuns, ruleBlocker, sourceView, type CommitRequest } from '../daggerheart/automation/surfaces';
import { validateCatalog } from './validate';
import { withTexts } from '../test-support/automation-texts';
import { entityField, sourceRow, summonDialog } from '../daggerheart/automation/widgets';
import { installFakeDom, openDialog, type FakeElement } from '../test-support/fake-dom';
import { testEntry } from '../test-support/test-catalogs';
import type { CompendiumEntry } from '../daggerheart/compendium';
import { pluralName } from './text-source';
import { sharedJoin, sharedPlural, sharedText } from '../daggerheart/text-catalog';
import { trackCountText } from '../daggerheart/texts';

type Step = { type: string; id?: string; label?: string; resource?: string; name?: string; unavailable?: string };
const CLASS = testEntry<CompendiumEntry>('classes', 'test-summon-entities-class');
const SUBCLASS = testEntry<CompendiumEntry>('classes', 'test-summon-entities-class-manifest-path-foundation');
const FEATURES = [...CLASS.features!, ...SUBCLASS.features!];
const steps = (feature: { automation?: unknown }) => ((feature.automation as Automation | undefined)?.rules ?? []).flatMap(rule => rule.steps as Step[]);
const ALL_STEPS = FEATURES.flatMap(steps);
/** The summoning feature (the circles and the summon action) and the circles' resource ids, labels and entity names. */
const SUMMONING = FEATURES.find(feature => steps(feature).some(step => step.type === 'summonEntities'))!;
const CIRCLES = ALL_STEPS.filter(step => step.type === 'resource' && /circle/.test(step.id!)).map(step => step.id!);
const LABELS = CIRCLES.map(id => ALL_STEPS.find(step => step.id === id && step.type === 'resource')!.label!);
const NAMES = CIRCLES.map(id => ALL_STEPS.find(step => step.type === 'entityPool' && step.resource === id)!.name!);
/** The feature holding a circle's entity. */
const ENTITY_FEATURES = CIRCLES.map(id => FEATURES.find(feature => steps(feature).some(step => step.type === 'entityPool' && step.resource === id))!.name);
const EXTRA = ALL_STEPS.find(step => step.type === 'resource' && step.id !== undefined && !CIRCLES.includes(step.id))!;
const FULL = ALL_STEPS.find(step => step.type === 'summonEntities')!.unavailable!;
const POOLS = [...CIRCLES, EXTRA.id!];

// The shown texts, built from the texts in use (the engine's own problem wording stays literal).
const summonedText = (count: number, name: string, label: string) => sharedText('report.summoned', { count, name, label });
const summoned = (count: number, circle: number) => summonedText(count, count === 1 ? NAMES[circle] : pluralName(NAMES[circle]), LABELS[circle]);
const spent = (track: string) => sharedText('report.spent', { cost: trackCountText(track, 1) });
const extraDice = sharedText('report.gain', { amount: 3, resource: EXTRA.label! });
const totalProblem = (amount: number, room: number) => sharedPlural('blocked.summon.total', amount, { amount, room });

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/summoned-entities-batches.json', import.meta.url));

/** A summoner at `level`, with the class's and the subclass's feature rows, holding `circles` entities by circle. */
function summoner(level = 8, circles: number[] = [0, 0, 0, 0]): CharacterSheet {
  const c = emptyCharacter('Summoner');
  c.className = CLASS.name;
  c.subclass = SUBCLASS.name;
  c.level = level;
  c.hp.slots = 6; c.stress.slots = 6; c.stress.on = 0; c.hope.on = 4;
  c.traits.find(t => t.name === SUBCLASS.spellcastTrait)!.spellcast = true;
  c.features = FEATURES.map(f => ({ name: f.name, text: f.text ?? '', source: f.type === 'subclass' ? SUBCLASS.name : CLASS.name,
    automation: structuredClone(f.automation) })) as unknown as Feature[];
  syncDerived(c);
  c.resources = { ...c.resources, ...Object.fromEntries(circles.map((n, i) => [CIRCLES[i], n])) };
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function v2(c: CharacterSheet, answer?: (request: SummonRequest) => Record<string, number> | typeof CANCELLED) {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  const requests: SummonRequest[] = [];
  const ctx = { ...sheetContext(c, { sources }), interactions: { summonEntities: (request: SummonRequest) => {
    requests.push(request);
    return answer ? answer(request) : CANCELLED;
  } } };
  const source = sources.find(item => item.name === SUMMONING.name)!;
  const rule = source.automation.rules.find(item => item.id === 'action-summon')!;
  return { ctx, sources, source, rule, requests };
}

/** Pool IDs by circle index. */
const poolId = (circle: number) => `pool:${CIRCLES[circle]}`;
const byPool = (additions: Record<number, number>) => Object.fromEntries(Object.entries(additions).map(([i, n]) => [poolId(Number(i)), n]));

describe('summons', () => {
  it.each([
    [8, [0, 0, 0, 0], [8, 8, 8, 1], [8, 0, 8]], [8, [2, 1, 3, 0], [6, 7, 5, 1], [8, 6, 2]],
    [3, [1, 0, 0, 0], [2, 3, 3, 1], [3, 1, 2]], [8, [0, 2, 0, 1], [8, 6, 8, 0], [8, 3, 5]],
  ] as const)('offers the circles and limits (level %i, circles %j)', (level, circles, space, limits) => {
    const { ctx, source } = v2(summoner(level, [...circles]));
    const pools = summonPools(ctx, source);
    expect(pools.pools).toEqual(NAMES.map((name, i) => ({ id: poolId(i), name, label: LABELS[i], held: circles[i], space: space[i] })));
    expect([pools.total ?? Infinity, pools.held, pools.room ?? Infinity]).toEqual(limits);
  });

  it('words every summon problem', () => {
    const { ctx, source } = v2(summoner(8, [2, 1, 3, 0]));
    const request = { ...summonPools(ctx, source), perAction: 4 };
    for (const [additions, problem] of <[Record<string, number>, string | null][]>[[{}, null], [byPool({ 0: 1 }), null],
      [byPool({ 3: 2 }), sharedText('blocked.summon.poolSpace', { label: LABELS[3], amount: 1, name: NAMES[3] })], [byPool({ 0: 1.5 }), sharedText('blocked.summon.wholeNumbers')],
      [byPool({ 0: -1 }), sharedText('blocked.summon.wholeNumbers')], [byPool({ 1: 3 }), totalProblem(8, 2)],
      [byPool({ 0: 2, 1: 1 }), totalProblem(8, 2)],
      [{ 'pool:test-summon-circle-9': 1 }, sharedText('blocked.summon.notUnlocked')]])
      expect(summonProblem(request, additions), JSON.stringify(additions)).toBe(problem);
    const fullV2 = v2(summoner(3, [1, 1, 1, 0]));
    const fullRequest = { ...summonPools(fullV2.ctx, fullV2.source), perAction: 1 };
    expect(summonProblem(fullRequest, byPool({ 3: 1 }))).toBe(totalProblem(3, 0));
  });

  it.each([[[3, 1, 2, 2], true], [[0, 0, 0, 1], false], [[2, 2, 2, 2], true]])('blocks the button when the Entity limit is reached (circles %j)', async (circles, full) => {
    const { ctx, source, rule } = v2(summoner(8, circles));
    expect(await ruleBlocker(ctx, source, rule) ?? null).toBe(full ? FULL : null);
  });

  it('reports the Entity limit before an unpayable cost', async () => {
    const two = summoner(2, [1, 1, 0, 0]);
    two.stress.on = two.stress.slots;
    const { ctx, source, rule } = v2(two);
    expect(await ruleBlocker(ctx, source, rule)).toBe(FULL);
  });

  async function summon(level: number, circles: number[], additions: Record<number, number>) {
    const two = summoner(level, [...circles]);
    const run = v2(two, () => byPool(additions));
    const result = await runRule(run.ctx, run.source, 'action-summon');
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    const report = actionReport(run.ctx, run.source, run.rule, result, { actor: two.name });
    return { two, result, report, run };
  }

  it.each([
    [8, [0, 0, 0, 0], { 0: 1, 1: 2 }, [1, 2, 0, 0, 0], [summoned(1, 0), summoned(2, 1)]],
    [8, [1, 0, 0, 0], { 3: 1 }, [1, 0, 0, 1, 3], [summoned(1, 3), extraDice]],
    [8, [0, 1, 0, 0], { 2: 2, 3: 1 }, [0, 1, 2, 1, 3], [summoned(2, 2), summoned(1, 3), extraDice]],
  ] as const)('summons: the circles, Stress, extra dice and report lines (level %i, %j, %j)',
    async (level, circles, additions, pools, lines) => {
      const { result, report } = await summon(level, [...circles], additions);
      expect(POOLS.map(id => result.state.pools?.[id] ?? 0)).toEqual(pools);
      expect(result.state.actors.self.tracks.stress.marked).toBe(1);
      expect(report.lines).toEqual([spent('stress'), ...lines]);
    });

  it('refuses an answer that breaks a limit', async () => {
    const two = summoner(3, [0, 0, 0, 0]);
    const run = v2(two, () => byPool({ 0: 3 }));
    const result = await runRule(run.ctx, run.source, 'action-summon');
    expect(result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'interaction', message: sharedPlural('blocked.summon.perAction', 2, { amount: 2 }) }] });
    const none = v2(two, () => ({}));
    expect(await runRule(none.ctx, none.source, 'action-summon'))
      .toMatchObject({ status: 'failed', diagnostics: [{ message: sharedText('blocked.summon.none') }] });
  });

  it('commits a summon as one run per source, so each part is checked as its own source', async () => {
    const { result, run } = await summon(8, [0, 0, 0, 0], { 0: 1, 3: 1 });
    const runs = commitRuns(run.ctx, run.sources, run.source, run.rule, result, { actor: 'Summoner' });
    expect(runs.map(item => [item.source.name, item.result.operations.map(op => op.type), item.folded.map(op => op.type)])).toEqual([
      [SUMMONING.name, ['spend'], []],
      [ENTITY_FEATURES[0], ['change'], ['summonEntities']],
      [ENTITY_FEATURES[3], ['change', 'change'], ['summonEntities']],
    ]);
    expect(runs[0].report.lines).toEqual([spent('stress'), summoned(1, 0), summoned(1, 3), extraDice]);
    expect(runs.slice(1).map(item => item.report.lines)).toEqual([[], []]);
    const request: CommitRequest = { actor: 'self', sources: run.sources, label: 'Summon Entities', runs };
    const batch = buildRequestBatch(request, { self: 'pc-1' });
    expect(batch.runs!.map(item => [item.operations, item.rule])).toEqual([[1, 'action-summon'], [1, 'action-summon'], [2, 'action-summon']]);
    expect(batch.operations.map(op => op.type)).toEqual(['spend', 'change', 'change', 'change']);
  });

  /** The start sheet the host reads: the whole sheet, with its features' saved state. */
  const hostStart = (c: CharacterSheet) => structuredClone(c);

  it('pins the batches of the runtime for the host, with the resulting circles, Stress and extra dice', async () => {
    const scenarios = [];
    // Scenario 1 must summon the fourth circle's entity (its extra dice are another feature's pool) and scenario 2 must be at
    // level 5 summoning into one circle: AutomationBatchSummonTest edits those two.
    for (const [name, level, circles, additions, pools] of [
      ['an entity of the first circle and two of the second', 8, [0, 0, 0, 0], { 0: 1, 1: 2 }, [1, 2, 0, 0, 0]],
      ['the fourth circle\'s entity gains three extra dice', 8, [1, 0, 0, 0], { 3: 1 }, [1, 0, 0, 1, 3]],
      ['three entities of the second circle at level 5', 5, [0, 0, 0, 0], { 1: 3 }, [0, 3, 0, 0, 0]],
    ] as const) {
      const { two, result, run } = await summon(level, [...circles], additions);
      expect(POOLS.map(id => result.state.pools?.[id] ?? 0)).toEqual(pools);
      const runs = commitRuns(run.ctx, run.sources, run.source, run.rule, result, { actor: two.name });
      const request = buildRequestBatch({ actor: 'self', sources: run.sources, label: 'Summon Entities', runs }, { self: 'ACTOR' });
      delete request.requestId;
      const expected = { resources: Object.fromEntries(POOLS.map((id, i) => [id, pools[i]])), stressOn: 1 };
      scenarios.push({ name, start: hostStart(two), request, expected });
    }
    if (process.env.UPDATE_SUMMON_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});

/** A differently named feature reusing the primitives: its own local resource, entity name, limit, group and reaction. */
const BEAST_CALLER: Automation = withTexts({ rules: [
  { id: 'resources', trigger: { type: 'passive' }, steps: [
    { type: 'resource', id: 'pack', label: 'Pack', initial: 0, max: 3, group: 'Beasts', groupMax: 4 },
    { type: 'resource', id: 'flock', label: 'Flock', initial: 1, max: 5, group: 'Beasts', groupMax: 4 },
    { type: 'entityPool', resource: 'pack', name: 'Wolf' },
    { type: 'entityPool', resource: 'flock', name: 'Raven' },
  ] },
  { id: 'call', label: 'Call the Wild', trigger: { type: 'action' }, steps: [
    { type: 'spend', resource: { track: 'hope' }, amount: 1 }, { type: 'summonEntities', count: 2, unavailable: '{source}: the beasts are all here' }] },
  { id: 'howl', trigger: { type: 'event', event: 'entities.summoned' }, condition: { expr: 'event.entities.resource == "pack"' },
    steps: [{ type: 'report', text: '{n} wolves howl', values: { n: { expr: 'event.entities.count' } } }] },
] }, 'Beast Caller', 'Class');

function beastCaller(pack: number, flock: number): { c: CharacterSheet; source: RuntimeSource; rule: Rule } {
  const c = emptyCharacter('Ranger');
  c.hope.on = 3;
  c.features = [{ name: 'Beast Caller', text: '', source: 'Class', automation: structuredClone(BEAST_CALLER) }];
  expect(syncAutomationState(c)).toBeUndefined();
  const key = c.features[0].instanceId!;
  c.automationState ??= { version: 1, sources: {} };
  c.automationState.sources[key] = { source: { kind: 'feature', name: 'Beast Caller' }, resources: { pack, flock } };
  const source = sheetSources(c).sources[0];
  return { c, source, rule: source.automation.rules.find(item => item.id === 'call')! };
}

describe('reuse: a differently named feature with local resources', () => {
  it('validates, offers its own pools and group limit, and reacts only to its wolves', async () => {
    expect(() => validateCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'classes', entries: [{ id: 'x', name: 'Beast Caller', automation: BEAST_CALLER }] })).not.toThrow();
    const { c, source } = beastCaller(1, 1);
    const requests: SummonRequest[] = [];
    const ctx = { ...sheetContext(c, { sources: [source] }), interactions: { summonEntities: (request: SummonRequest) => {
      requests.push(request);
      return { [`local:${source.key}/pack`]: 1, [`local:${source.key}/flock`]: 1 };
    } } };
    const result = await runRule(ctx, source, 'call');
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(requests[0]).toEqual({ prompt: 'Call the Wild', perAction: 2, total: 4, held: 2, room: 2, pools: [
      { id: `local:${source.key}/pack`, name: 'Wolf', label: 'Pack', held: 1, space: 2 },
      { id: `local:${source.key}/flock`, name: 'Raven', label: 'Flock', held: 1, space: 4 }] });
    expect(result.state.sources[source.key].resources).toEqual({ pack: 2, flock: 2 });
    expect(result.segments).toBeUndefined();
    expect(actionReport(ctx, source, source.automation.rules[1], result, { actor: 'Ranger' }).lines)
      .toEqual([spent('hope'), summonedText(1, 'Wolf', 'Pack'), '1 wolves howl', summonedText(1, 'Raven', 'Flock')]);
  });

  it('names a summon inside a template by the rule that called it', async () => {
    const { c, source } = beastCaller(1, 1);
    const call = source.automation.rules.find(item => item.id === 'call')!;
    const summon = call.steps.pop()!;
    call.steps.push({ type: 'call', template: 'summon-beasts', args: {} } as Rule['steps'][number]);
    const requests: SummonRequest[] = [];
    const ctx = { ...sheetContext(c, { sources: [source] }), templates: [{ id: 'summon-beasts', parameters: {}, steps: [summon] }], interactions: { summonEntities: (request: SummonRequest) => {
      requests.push(request);
      return { [`local:${source.key}/pack`]: 1, [`local:${source.key}/flock`]: 1 };
    } } };
    const result = await runRule(ctx, source, 'call');
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(requests[0].prompt).toBe('Call the Wild');
  });

  it('blocks with its own message once its group is full', async () => {
    const { c, source, rule } = beastCaller(3, 1);
    expect(await ruleBlocker(sheetContext(c, { sources: [source] }), source, rule)).toBe('Beast Caller: the beasts are all here');
  });
});

describe('entity display and entity-change reports', () => {
  const KEEPER: Automation = withTexts({ rules: [
    { id: 'make', label: 'Make', trigger: { type: 'action' }, steps: [{ type: 'createEntity', kind: 'golem', name: 'Clay Golem', stats: { hp: 3, armor: 1 }, as: 'golem' }] },
    { id: 'hurt', label: 'Hurt', trigger: { type: 'action' }, steps: [
      { type: 'selectEntities', prompt: 'Which?', kind: 'golem', min: 1, max: 1, as: 'chosen' },
      { type: 'forEach', collection: { expr: 'results.chosen' }, item: 'one', maxIterations: 1, steps: [
        { type: 'updateEntity', entity: { expr: 'locals.one' }, operation: 'add', stats: { hp: -1 } }] }] },
    { id: 'drop', label: 'Drop', trigger: { type: 'action' }, steps: [
      { type: 'selectEntities', prompt: 'Which?', kind: 'golem', min: 1, max: 1, as: 'chosen' },
      { type: 'forEach', collection: { expr: 'results.chosen' }, item: 'one', maxIterations: 1, steps: [{ type: 'removeEntity', entity: { expr: 'locals.one' } }] }] },
  ] }, 'Golem Keeper', 'Class');

  const golemStats = (hp: number) => [['hp', hp], ['armor', 1]].map(([stat, amount]) => sharedText('report.entity.stat', { stat, amount: String(amount) }))
    .join(sharedJoin('report.entity.statJoin'));

  it('reports created, updated and removed entities by name and shows the held ones on the source row', async () => {
    const c = emptyCharacter('Artificer');
    c.features = [{ name: 'Golem Keeper', text: '', source: 'Class', automation: structuredClone(KEEPER) }];
    expect(syncAutomationState(c)).toBeUndefined();
    const source = sheetSources(c).sources[0];
    const base = sheetContext(c, { sources: [source] });
    const made = await runRule(base, source, 'make');
    if (made.status !== 'completed') throw new Error(JSON.stringify(made));
    expect(actionReport(base, source, KEEPER.rules[0], made, { actor: 'A' }).lines).toEqual([sharedText('report.entity.addedStats', { name: 'Clay Golem', stats: golemStats(3) })]);
    const ctx = { ...base, state: made.state, interactions: { selectEntities: () => ['golem-1'] } };
    const hurt = await runRule(ctx, source, 'hurt');
    if (hurt.status !== 'completed') throw new Error(JSON.stringify(hurt));
    expect(actionReport(ctx, source, KEEPER.rules[1], hurt, { actor: 'A' }).lines).toEqual([sharedText('report.entity.updatedStats', { name: 'Clay Golem', stats: golemStats(2) })]);
    const dropped = await runRule({ ...ctx, state: hurt.state }, source, 'drop');
    if (dropped.status !== 'completed') throw new Error(JSON.stringify(dropped));
    expect(actionReport({ ...ctx, state: hurt.state }, source, KEEPER.rules[2], dropped, { actor: 'A' }).lines).toEqual([sharedText('report.entity.removed', { name: 'Clay Golem' })]);

    const view = await sourceView({ ...base, state: hurt.state }, source, { actor: 'A' });
    expect(view.entities).toEqual([{ id: 'golem-1', kind: 'golem', name: 'Clay Golem', stats: { hp: 2, armor: 1 } }]);
    installFakeDom();
    const field = entityField(view.entities[0]) as unknown as FakeElement;
    expect(field.text()).toBe('Clay Golemhp 2, armor 1');
    expect(field.querySelector('output')!.ariaLabel).toBe('Clay Golem');
    const row = sourceRow(view, 'Golem Keeper', async () => {}) as unknown as FakeElement;
    expect(row.querySelectorAll('.entity-field').map(item => item.text())).toEqual(['Clay Golemhp 2, armor 1']);
    vi.unstubAllGlobals();
  });
});

describe('summon dialog', () => {
  afterEach(() => { vi.unstubAllGlobals(); });

  it('shows the rows, status and problems and resolves the entities per pool', async () => {
    const { body } = installFakeDom();
    const request: SummonRequest = { prompt: 'Summon Entities', perAction: 2, total: 8, held: 3, room: 5, pools: [
      { id: 'pool:a', name: 'Test Wisp', label: 'Circle A', held: 1, space: 7 },
      { id: 'pool:b', name: 'Test Imp', label: 'Circle B', held: 2, space: 6 }] };
    const pending = summonDialog(request);
    const dialog = openDialog(body, 'Summon Entities')!;
    expect(dialog.classList.contains('dh-summon')).toBe(true);
    expect(dialog.querySelectorAll('.dh-summon-row span').map(span => span.text()))
      .toEqual(['Test Wisp - Circle A (1 held)', 'Test Imp - Circle B (2 held)']);
    expect(dialog.querySelector('p')!.text()).toBe(sharedText('widgets.summon.status', { sum: 0, perAction: 2, held: 3, total: 8 }));
    expect(dialog.buttons(sharedText('widgets.summon.go'))[0].disabled).toBe(true);
    const [first, second] = dialog.querySelectorAll('input');
    first.value = '2'; await first.dispatch('change');
    second.value = '1'; await second.dispatch('change');
    expect(dialog.querySelector('.error')!.text()).toBe(sharedPlural('blocked.summon.perAction', 2, { amount: 2 }));
    expect(dialog.buttons(sharedText('widgets.summon.go'))[0].disabled).toBe(true);
    second.value = '0'; await second.dispatch('change');
    expect(dialog.querySelector('p')!.text()).toBe(sharedText('widgets.summon.status', { sum: 2, perAction: 2, held: 3, total: 8 }));
    await dialog.buttons(sharedText('widgets.summon.go'))[0].click();
    expect(await pending).toEqual({ 'pool:a': 2, 'pool:b': 0 });
  });

  it('resolves undefined when cancelled, and words an unlimited group', async () => {
    const { body } = installFakeDom();
    const pending = summonDialog({ prompt: 'Call', perAction: 1, total: null, held: 0, room: null,
      pools: [{ id: 'local:x/pack', name: 'Wolf', label: 'Pack', held: 0, space: 3 }] });
    const dialog = openDialog(body, 'Call')!;
    expect(dialog.querySelector('p')!.text()).toBe(sharedText('widgets.summon.status', { sum: 0, perAction: 1, held: 0, total: Infinity }));
    await dialog.buttons(sharedText('dialog.cancel'))[0].click();
    expect(await pending).toBeUndefined();
  });
});
