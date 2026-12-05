// Generic entities and summons: the Summoner's `entityPool` declarations, `summonEntities` step and `entities.summoned` rules
// run on Summoner sheets whose feature rows are frozen in test-support/fixtures/automation/summoned-entities.json; the expected pools, limits, problems,
// blockers, results and report lines are literals. The batches the runtime builds are pinned in `j0-summon-batches.json`, which
// `AutomationBatchJ0Test` replays against the host. A reuse fixture ("Beast Caller") shows a differently named feature using the
// primitives with its own resource, names and limits.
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
import FEATURES from '../test-support/fixtures/automation/summoned-entities.json';
import { sharedJoin, sharedPlural, sharedText } from '../daggerheart/text-catalog';
import { trackCountText } from '../daggerheart/texts';

// The shown texts, built from the texts in use (the engine's own problem wording stays literal).
const summoned = (count: number, name: string, label: string) => sharedText('report.summoned', { count, name, label });
const spent = (track: string) => sharedText('report.spent', { cost: trackCountText(track, 1) });
const extraHopeDice = sharedText('report.gain', { amount: 3, resource: 'Extra Hope dice' });
const totalProblem = (amount: number, room: number) => sharedPlural('blocked.summon.total', amount, { amount, room });

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/j0-summon-batches.json', import.meta.url));

/** A Summoner of a subclass at `level`, with the class's and the subclass's feature rows. */
function summoner(subclass: 'necromancy' | 'theurgy', level = 8, circles: number[] = [0, 0, 0, 0]): CharacterSheet {
  const c = emptyCharacter('Summoner');
  c.className = 'Summoner';
  c.subclass = subclass === 'necromancy' ? 'Necromancy' : 'Theurgy';
  c.level = level;
  c.hp.slots = 6; c.stress.slots = 6; c.stress.on = 0; c.hope.on = 4;
  c.traits.find(t => t.name === 'Knowledge')!.spellcast = true;
  c.features = structuredClone([...FEATURES.summoner, ...FEATURES[subclass]]) as unknown as Feature[];
  syncDerived(c);
  c.resources = { ...c.resources, ...Object.fromEntries(circles.map((n, i) => [`summoner-circle-${i + 1}`, n])) };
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
  const source = sources.find(item => item.name === 'Summon Entity')!;
  const rule = source.automation.rules.find(item => item.id === 'action-summon')!;
  return { ctx, sources, source, rule, requests };
}

/** Pool IDs by circle resource. */
const poolId = (resource: string) => `pool:${resource}`;
const byPool = (additions: Record<string, number>) => Object.fromEntries(Object.entries(additions).map(([id, n]) => [poolId(id), n]));

describe('summons', () => {
  const THEURGY = ['Fate Spirit', 'Angel', 'Archangel', 'Divine Manifestation'];
  const NECROMANCY = ['Fate Spirit', 'Shambling Corpse', 'Ghost', 'Death Knight'];
  const LABELS = ['First Circle', 'Second Circle', 'Third Circle', 'Fourth Circle'];
  it.each([
    ['theurgy', 8, [0, 0, 0, 0], [8, 8, 8, 1], [8, 0, 8]], ['theurgy', 8, [2, 1, 3, 0], [6, 7, 5, 1], [8, 6, 2]],
    ['theurgy', 3, [1, 0, 0, 0], [2, 3, 3, 1], [3, 1, 2]], ['necromancy', 8, [0, 2, 0, 1], [8, 6, 8, 0], [8, 3, 5]],
    ['necromancy', 5, [0, 0, 0, 0], [5, 5, 5, 1], [5, 0, 5]],
  ] as const)('offers the circles and limits (%s, level %i, circles %j)', (subclass, level, circles, space, limits) => {
    const { ctx, source } = v2(summoner(subclass, level, [...circles]));
    const pools = summonPools(ctx, source);
    const names = subclass === 'theurgy' ? THEURGY : NECROMANCY;
    expect(pools.pools).toEqual(names.map((name, i) => ({ id: poolId(`summoner-circle-${i + 1}`), name, label: LABELS[i], held: circles[i], space: space[i] })));
    expect([pools.total ?? Infinity, pools.held, pools.room ?? Infinity]).toEqual(limits);
  });

  it('words every summon problem', () => {
    const { ctx, source } = v2(summoner('theurgy', 8, [2, 1, 3, 0]));
    const request = { ...summonPools(ctx, source), perAction: 4 };
    for (const [additions, problem] of <[Record<string, number>, string | null][]>[[{}, null], [{ 'summoner-circle-1': 1 }, null],
      [{ 'summoner-circle-4': 2 }, sharedText('blocked.summon.poolSpace', { label: 'Fourth Circle', amount: 1, name: 'Divine Manifestation' })], [{ 'summoner-circle-1': 1.5 }, sharedText('blocked.summon.wholeNumbers')],
      [{ 'summoner-circle-1': -1 }, sharedText('blocked.summon.wholeNumbers')], [{ 'summoner-circle-2': 3 }, totalProblem(8, 2)],
      [{ 'summoner-circle-1': 2, 'summoner-circle-2': 1 }, totalProblem(8, 2)],
      [{ 'summoner-circle-9': 1 }, sharedText('blocked.summon.notUnlocked')]])
      expect(summonProblem(request, byPool(additions)), JSON.stringify(additions)).toBe(problem);
    const fullV2 = v2(summoner('theurgy', 3, [1, 1, 1, 0]));
    const fullRequest = { ...summonPools(fullV2.ctx, fullV2.source), perAction: 1 };
    expect(summonProblem(fullRequest, byPool({ 'summoner-circle-4': 1 }))).toBe(totalProblem(3, 0));
  });

  it.each([[[3, 1, 2, 2], true], [[0, 0, 0, 1], false], [[2, 2, 2, 2], true]])('blocks the button when the Entity limit is reached (circles %j)', async (circles, full) => {
    const { ctx, source, rule } = v2(summoner('theurgy', 8, circles));
    expect(await ruleBlocker(ctx, source, rule) ?? null).toBe(full ? 'Your Entity limit is reached' : null);
  });

  it('reports the Entity limit before an unpayable cost', async () => {
    const two = summoner('theurgy', 2, [1, 1, 0, 0]);
    two.stress.on = two.stress.slots;
    const { ctx, source, rule } = v2(two);
    expect(await ruleBlocker(ctx, source, rule)).toBe('Your Entity limit is reached');
  });

  async function summon(subclass: 'necromancy' | 'theurgy', level: number, circles: number[], additions: Record<string, number>) {
    const two = summoner(subclass, level, [...circles]);
    const run = v2(two, () => byPool(additions));
    const result = await runRule(run.ctx, run.source, 'action-summon');
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    const report = actionReport(run.ctx, run.source, run.rule, result, { actor: two.name });
    return { two, result, report, run };
  }

  it.each([
    ['theurgy', 8, [0, 0, 0, 0], { 'summoner-circle-1': 1, 'summoner-circle-2': 2 }, [1, 2, 0, 0, 0],
      [summoned(1, 'Fate Spirit', 'First Circle'), summoned(2, 'Angels', 'Second Circle')]],
    ['theurgy', 8, [1, 0, 0, 0], { 'summoner-circle-4': 1 }, [1, 0, 0, 1, 3],
      [summoned(1, 'Divine Manifestation', 'Fourth Circle'), extraHopeDice]],
    ['theurgy', 8, [0, 1, 0, 0], { 'summoner-circle-3': 2, 'summoner-circle-4': 1 }, [0, 1, 2, 1, 3],
      [summoned(2, 'Archangels', 'Third Circle'), summoned(1, 'Divine Manifestation', 'Fourth Circle'), extraHopeDice]],
    ['necromancy', 5, [0, 0, 0, 0], { 'summoner-circle-2': 3 }, [0, 3, 0, 0, 0], [summoned(3, 'Shambling Corpses', 'Second Circle')]],
  ] as const)('summons: the circles, Stress, extra Hope dice and report lines (%s, level %i, %j, %j)',
    async (subclass, level, circles, additions, pools, lines) => {
      const { result, report } = await summon(subclass, level, [...circles], additions);
      expect(['summoner-circle-1', 'summoner-circle-2', 'summoner-circle-3', 'summoner-circle-4', 'summoner-hallowed-hope']
        .map(id => result.state.pools?.[id] ?? 0)).toEqual(pools);
      expect(result.state.actors.self.tracks.stress.marked).toBe(1);
      expect(report.lines).toEqual([spent('stress'), ...lines]);
    });

  it('refuses an answer that breaks a limit', async () => {
    const two = summoner('theurgy', 3, [0, 0, 0, 0]);
    const run = v2(two, () => byPool({ 'summoner-circle-1': 3 }));
    const result = await runRule(run.ctx, run.source, 'action-summon');
    expect(result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'interaction', message: sharedPlural('blocked.summon.perAction', 2, { amount: 2 }) }] });
    const none = v2(two, () => ({}));
    expect(await runRule(none.ctx, none.source, 'action-summon'))
      .toMatchObject({ status: 'failed', diagnostics: [{ message: sharedText('blocked.summon.none') }] });
  });

  it('commits a summon as one run per source, so each part is checked as its own source', async () => {
    const { result, run } = await summon('theurgy', 8, [0, 0, 0, 0], { 'summoner-circle-1': 1, 'summoner-circle-4': 1 });
    const runs = commitRuns(run.ctx, run.sources, run.source, run.rule, result, { actor: 'Summoner' });
    expect(runs.map(item => [item.source.name, item.result.operations.map(op => op.type), item.folded.map(op => op.type)])).toEqual([
      ['Summon Entity', ['spend'], []],
      ['First Circle - Fate Spirit', ['change'], ['summonEntities']],
      ['Fourth Circle - Divine Manifestation', ['change', 'change'], ['summonEntities']],
    ]);
    expect(runs[0].report.lines).toEqual([spent('stress'), summoned(1, 'Fate Spirit', 'First Circle'),
      summoned(1, 'Divine Manifestation', 'Fourth Circle'), extraHopeDice]);
    expect(runs.slice(1).map(item => item.report.lines)).toEqual([[], []]);
    const request: CommitRequest = { actor: 'self', sources: run.sources, label: 'Summon Entities', runs };
    const batch = buildRequestBatch(request, { self: 'pc-1' });
    expect(batch.runs!.map(item => [item.operations, item.rule])).toEqual([[1, 'action-summon'], [1, 'action-summon'], [2, 'action-summon']]);
    expect(batch.operations.map(op => op.type)).toEqual(['spend', 'change', 'change', 'change']);
  });

  /** The start sheet the host reads: the whole Summoner sheet, with its features' saved state. */
  const hostStart = (c: CharacterSheet) => structuredClone(c);

  it('pins the batches of the runtime for the host, with the resulting circles, Stress and extra Hope dice', async () => {
    const pinned = JSON.parse(readFileSync(FIXTURE, 'utf8')) as Array<{ name: string; expected: { resources: Record<string, number>; stressOn: number } }>;
    const scenarios = [];
    for (const [name, subclass, level, circles, additions] of [
      ['theurgy: a Fate Spirit and two Angels', 'theurgy', 8, [0, 0, 0, 0], { 'summoner-circle-1': 1, 'summoner-circle-2': 2 }],
      ['theurgy: a Divine Manifestation gains three extra Hope dice', 'theurgy', 8, [1, 0, 0, 0], { 'summoner-circle-4': 1 }],
      ['necromancy: three Shambling Corpses', 'necromancy', 5, [0, 0, 0, 0], { 'summoner-circle-2': 3 }],
    ] as const) {
      const { two, result, run } = await summon(subclass, level, [...circles], additions);
      const runs = commitRuns(run.ctx, run.sources, run.source, run.rule, result, { actor: two.name });
      const request = buildRequestBatch({ actor: 'self', sources: run.sources, label: 'Summon Entities', runs }, { self: 'ACTOR' });
      delete request.requestId;
      // The expected circles, Stress and extra Hope dice are kept as pinned.
      const expected = pinned.find(item => item.name === name)!.expected;
      expect(expected.stressOn).toBe(1);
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
      .toEqual([spent('hope'), summoned(1, 'Wolf', 'Pack'), '1 wolves howl', summoned(1, 'Raven', 'Flock')]);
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
      { id: 'pool:a', name: 'Fate Spirit', label: 'First Circle', held: 1, space: 7 },
      { id: 'pool:b', name: 'Angel', label: 'Second Circle', held: 2, space: 6 }] };
    const pending = summonDialog(request);
    const dialog = openDialog(body, 'Summon Entities')!;
    expect(dialog.classList.contains('dh-summon')).toBe(true);
    expect(dialog.querySelectorAll('.dh-summon-row span').map(span => span.text()))
      .toEqual(['Fate Spirit - First Circle (1 held)', 'Angel - Second Circle (2 held)']);
    expect(dialog.querySelector('p')!.text()).toBe(sharedText('widgets.summon.status', { sum: 0, perAction: 2, held: 3, total: 8 }));
    expect(dialog.buttons(sharedText('widgets.summon.go'))[0].disabled).toBe(true);
    const [first, second] = dialog.querySelectorAll('input');
    first.value = '2'; await first.dispatch('input');
    second.value = '1'; await second.dispatch('input');
    expect(dialog.querySelector('.error')!.text()).toBe(sharedPlural('blocked.summon.perAction', 2, { amount: 2 }));
    expect(dialog.buttons(sharedText('widgets.summon.go'))[0].disabled).toBe(true);
    second.value = '0'; await second.dispatch('input');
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
