// Task J0: generic entities and summons. v1's Summoner (`Automation.entity`, `ActionDef.summon`; engine.ts `summonCircles`,
// `summonLimits`, `summonProblem`, `summonEntities`, the summon branch of `actionBlocker` and view.ts's summon dialog) converts to
// `entityPool` declarations, a `summonEntities` step and `entities.summoned` rules. The tests ran v1's real code and the v2
// runtime on the same Summoner sheets; v1's code is retired (task M2), so its pools, limits, problems, blockers, results and report
// lines are literals. The batches the
// v2 runtime builds are pinned in `j0-summon-batches.json`, which `AutomationBatchJ0Test` replays against the host. A reuse
// fixture ("Beast Caller") shows a differently named feature using the primitives with its own resource, names and limits.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { v1Catalog } from '../catalog-fixtures';
import { syncAutomationState } from '../daggerheart/automation-state';
import { emptyCharacter, type CharacterSheet } from '../daggerheart/data';
import { syncDerived } from '../daggerheart/engine';
import { buildRequestBatch } from './batch';
import { convertV1Automation } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { sheetContext, sheetSources } from './dispatch';
import { CANCELLED, runRule, summonPools, summonProblem, type RuntimeSource, type SummonRequest } from './runtime';
import type { Automation, Rule } from './schema';
import { actionReport, commitRuns, ruleBlocker, sourceView, type V2CommitRequest } from './surfaces';
import { validateCatalog } from './validate';
import { withTexts } from './test-texts';
import { entityField, sourceRow, summonDialog } from './widgets';
import { installFakeDom, openDialog, type FakeElement } from './test-dom';
import type { Automation as V1Automation } from './v1-types';

type Feature = { name: string; text?: string; automation?: V1Automation };
type Entry = { id: string; kind: string; stage?: string; features?: Feature[] };
const classes = v1Catalog<{ entries: Entry[] }>('classes').entries;
const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/j0-summon-batches.json', import.meta.url));

/** v1 Summoner of a subclass at `level`, with every feature's v1 automation, or (`version` 2) each that converts as v2. */
function summoner(version: 1 | 2, subclass: 'necromancy' | 'theurgy', level = 8, circles: number[] = [0, 0, 0, 0]): CharacterSheet {
  const c = emptyCharacter('Summoner');
  c.className = 'Summoner';
  c.subclass = subclass === 'necromancy' ? 'Necromancy' : 'Theurgy';
  c.level = level;
  c.hp.slots = 6; c.stress.slots = 6; c.stress.on = 0; c.hope.on = 4;
  c.traits.find(t => t.name === 'Knowledge')!.spellcast = true;
  c.features = classes.filter(e => e.id === 'summoner' || e.id.startsWith(`summoner-${subclass}-`))
    .flatMap(e => (e.features ?? []).map(f => {
      const feature = { ...structuredClone(f), text: f.text ?? '', source: e.kind === 'class' ? 'Class feature - Summoner' : `Subclass ${e.stage}` };
      if (version === 2 && feature.automation) {
        // Task TX3a: the texts named as the row shows them (its origin: the class name, or the row's whole subclass source).
        const names = { source: f.name, origin: e.kind === 'class' ? 'Summoner' : feature.source };
        try { feature.automation = convertV1Automation(structuredClone(feature.automation), 'classes', '/automation', new Map(), undefined, f.name,
          names) as unknown as V1Automation; }
        catch (error) { if (!(error instanceof CatalogValidationError)) throw error; }
      }
      return feature;
    }));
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

/** v2 pool IDs by v1 circle resource. */
const poolId = (resource: string) => `pool:${resource}`;
const byPool = (additions: Record<string, number>) => Object.fromEntries(Object.entries(additions).map(([id, n]) => [poolId(id), n]));

describe('J0 conversion', () => {
  it('converts the summon action, the circle entities and the entity steps to primitives', () => {
    const c = summoner(2, 'theurgy');
    const auto = (name: string) => c.features.find(f => f.name === name)!.automation as unknown as Automation;
    expect(auto('Summon Entity').rules.find(rule => rule.id === 'action-summon')!.steps)
      .toEqual([{ type: 'spend', resource: { track: 'stress' }, amount: 1 }, { type: 'summonEntities', count: { expr: 'actor.tier' }, unavailable: 'Your Entity limit is reached' }]);
    expect(auto('Second Circle - Angel').rules).toEqual([
      { id: 'pool-bindings', trigger: { type: 'passive' }, steps: [{ type: 'bindPool', id: 'summoner-circle-2', pool: 'summoner-circle-2', access: 'write' }] },
      { id: 'entity', trigger: { type: 'passive' }, steps: [{ type: 'entityPool', resource: 'summoner-circle-2', name: 'Angel' }] },
    ]);
    expect(auto('Fourth Circle - Divine Manifestation').rules.find(rule => rule.id === 'entity-summoned')).toEqual({
      id: 'entity-summoned', trigger: { type: 'event', event: 'entities.summoned' }, label: 'Fourth Circle - Divine Manifestation',
      steps: [{ type: 'change', operation: 'gain', resource: { resource: 'summoner-hallowed-hope' }, amount: 3 }] });
    for (const name of ['Summon Entity', 'First Circle - Fate Spirit', 'Second Circle - Angel', 'Third Circle - Archangel', 'Fourth Circle - Divine Manifestation'])
      expect(() => validateCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'classes', entries: [{ id: 'x', name, automation: auto(name) }] })).not.toThrow();
  });

  it('rejects the fields v1 never reaches beside a summon, and summon on a roll option or trigger', () => {
    const reason = (automation: unknown) => {
      try { convertV1Automation(automation, 'classes', '/automation'); } catch (error) {
        if (error instanceof CatalogValidationError) return error.diagnostics[0].code;
        throw error;
      }
      return '';
    };
    expect(reason({ actions: [{ id: 's', label: 'S', summon: { count: 1 }, confirm: 'Sure?' }] })).toBe('v1-ambiguous');
    expect(reason({ actions: [{ id: 's', label: 'S', summon: { count: 1 }, actionRoll: { trait: 'spellcast' } }] })).toBe('v1-ambiguous');
    expect(reason({ rollTriggers: [{ id: 's', label: 'S', on: 'attack', summon: { count: 1 } }] })).toBe('v1-unsupported');
    expect(reason({ entity: { resource: 'hp', name: 'Ghost' } })).toBe('v1-resource');
  });
});

// v1's summon code (engine.ts summonCircles, summonLimits, summonProblem, summonEntities and actionBlocker) is retired in task M2;
// what it gave on these sheets is asserted as literals.
describe('J0 browser parity with v1 (engine.ts summon code)', () => {
  const THEURGY = ['Fate Spirit', 'Angel', 'Archangel', 'Divine Manifestation'];
  const NECROMANCY = ['Fate Spirit', 'Shambling Corpse', 'Ghost', 'Death Knight'];
  const LABELS = ['First Circle', 'Second Circle', 'Third Circle', 'Fourth Circle'];
  it.each([
    ['theurgy', 8, [0, 0, 0, 0], [8, 8, 8, 1], [8, 0, 8]], ['theurgy', 8, [2, 1, 3, 0], [6, 7, 5, 1], [8, 6, 2]],
    ['theurgy', 3, [1, 0, 0, 0], [2, 3, 3, 1], [3, 1, 2]], ['necromancy', 8, [0, 2, 0, 1], [8, 6, 8, 0], [8, 3, 5]],
    ['necromancy', 5, [0, 0, 0, 0], [5, 5, 5, 1], [5, 0, 5]],
  ] as const)('offers the same circles and limits (%s, level %i, circles %j)', (subclass, level, circles, space, limits) => {
    const { ctx, source } = v2(summoner(2, subclass, level, [...circles]));
    const pools = summonPools(ctx, source);
    const names = subclass === 'theurgy' ? THEURGY : NECROMANCY;
    expect(pools.pools).toEqual(names.map((name, i) => ({ id: poolId(`summoner-circle-${i + 1}`), name, label: LABELS[i], held: circles[i], space: space[i] })));
    expect([pools.total ?? Infinity, pools.held, pools.room ?? Infinity]).toEqual(limits);
  });

  it('words every summon problem as v1 does', () => {
    const { ctx, source } = v2(summoner(2, 'theurgy', 8, [2, 1, 3, 0]));
    const request = { ...summonPools(ctx, source), perAction: 4 };
    for (const [additions, problem] of <[Record<string, number>, string | null][]>[[{}, null], [{ 'summoner-circle-1': 1 }, null],
      [{ 'summoner-circle-4': 2 }, 'Fourth Circle can hold 1 more Divine Manifestation.'], [{ 'summoner-circle-1': 1.5 }, 'Enter whole numbers of Entities.'],
      [{ 'summoner-circle-1': -1 }, 'Enter whole numbers of Entities.'], [{ 'summoner-circle-2': 3 }, 'You can hold 8 Entities in total; 2 more fit.'],
      [{ 'summoner-circle-1': 2, 'summoner-circle-2': 1 }, 'You can hold 8 Entities in total; 2 more fit.'],
      [{ 'summoner-circle-9': 1 }, 'That circle is not unlocked.']])
      expect(summonProblem(request, byPool(additions)), JSON.stringify(additions)).toBe(problem);
    const fullV2 = v2(summoner(2, 'theurgy', 3, [1, 1, 1, 0]));
    const fullRequest = { ...summonPools(fullV2.ctx, fullV2.source), perAction: 1 };
    expect(summonProblem(fullRequest, byPool({ 'summoner-circle-4': 1 }))).toBe('You can hold 3 Entities in total; 0 more fit.');
  });

  it.each([[[3, 1, 2, 2], true], [[0, 0, 0, 1], false], [[2, 2, 2, 2], true]])('blocks the button as v1 when the Entity limit is reached (circles %j)', async (circles, full) => {
    const { ctx, source, rule } = v2(summoner(2, 'theurgy', 8, circles));
    expect(await ruleBlocker(ctx, source, rule) ?? null).toBe(full ? 'Your Entity limit is reached' : null);
  });

  it('reports the Entity limit before an unpayable cost, as v1 checks it first', async () => {
    const two = summoner(2, 'theurgy', 2, [1, 1, 0, 0]);
    two.stress.on = two.stress.slots;
    const { ctx, source, rule } = v2(two);
    expect(await ruleBlocker(ctx, source, rule)).toBe('Your Entity limit is reached');
  });

  async function summon(subclass: 'necromancy' | 'theurgy', level: number, circles: number[], additions: Record<string, number>) {
    const two = summoner(2, subclass, level, [...circles]);
    const run = v2(two, () => byPool(additions));
    const result = await runRule(run.ctx, run.source, 'action-summon');
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    const report = actionReport(run.ctx, run.source, run.rule, result, { actor: two.name });
    return { two, result, report, run };
  }

  it.each([
    ['theurgy', 8, [0, 0, 0, 0], { 'summoner-circle-1': 1, 'summoner-circle-2': 2 }, [1, 2, 0, 0, 0],
      ['summoned 1 Fate Spirit (First Circle)', 'summoned 2 Angels (Second Circle)']],
    ['theurgy', 8, [1, 0, 0, 0], { 'summoner-circle-4': 1 }, [1, 0, 0, 1, 3],
      ['summoned 1 Divine Manifestation (Fourth Circle)', 'gained 3 Extra Hope dice']],
    ['theurgy', 8, [0, 1, 0, 0], { 'summoner-circle-3': 2, 'summoner-circle-4': 1 }, [0, 1, 2, 1, 3],
      ['summoned 2 Archangels (Third Circle)', 'summoned 1 Divine Manifestation (Fourth Circle)', 'gained 3 Extra Hope dice']],
    ['necromancy', 5, [0, 0, 0, 0], { 'summoner-circle-2': 3 }, [0, 3, 0, 0, 0], ['summoned 3 Shambling Corpses (Second Circle)']],
  ] as const)('summons as v1: the same circles, Stress, extra Hope dice and report lines (%s, level %i, %j, %j)',
    async (subclass, level, circles, additions, pools, lines) => {
      const { result, report } = await summon(subclass, level, [...circles], additions);
      expect(['summoner-circle-1', 'summoner-circle-2', 'summoner-circle-3', 'summoner-circle-4', 'summoner-hallowed-hope']
        .map(id => result.state.pools?.[id] ?? 0)).toEqual(pools);
      expect(result.state.actors.self.tracks.stress.marked).toBe(1);
      expect(report.lines).toEqual(['spent 1 Stress', ...lines]);
    });

  it('refuses what v1 refuses when the answer breaks a limit', async () => {
    const two = summoner(2, 'theurgy', 3, [0, 0, 0, 0]);
    const run = v2(two, () => byPool({ 'summoner-circle-1': 3 }));
    const result = await runRule(run.ctx, run.source, 'action-summon');
    expect(result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'interaction', message: 'One summon adds at most 2 Entities.' }] });
    const none = v2(two, () => ({}));
    expect(await runRule(none.ctx, none.source, 'action-summon'))
      .toMatchObject({ status: 'failed', diagnostics: [{ message: 'Choose at least one Entity to summon.' }] });
  });

  it('commits a summon as one run per source, so each part is checked as its own source', async () => {
    const { result, run } = await summon('theurgy', 8, [0, 0, 0, 0], { 'summoner-circle-1': 1, 'summoner-circle-4': 1 });
    const runs = commitRuns(run.ctx, run.sources, run.source, run.rule, result, { actor: 'Summoner' });
    expect(runs.map(item => [item.source.name, item.result.operations.map(op => op.type), item.folded.map(op => op.type)])).toEqual([
      ['Summon Entity', ['spend'], []],
      ['First Circle - Fate Spirit', ['change'], ['summonEntities']],
      ['Fourth Circle - Divine Manifestation', ['change', 'change'], ['summonEntities']],
    ]);
    expect(runs[0].report.lines).toEqual(['spent 1 Stress', 'summoned 1 Fate Spirit (First Circle)', 'summoned 1 Divine Manifestation (Fourth Circle)',
      'gained 3 Extra Hope dice']);
    expect(runs.slice(1).map(item => item.report.lines)).toEqual([[], []]);
    const request: V2CommitRequest = { actor: 'self', sources: run.sources, label: 'Summon Entities', runs };
    const batch = buildRequestBatch(request, { self: 'pc-1' });
    expect(batch.runs!.map(item => [item.operations, item.rule])).toEqual([[1, 'action-summon'], [1, 'action-summon'], [2, 'action-summon']]);
    expect(batch.operations.map(op => op.type)).toEqual(['spend', 'change', 'change', 'change']);
  });

  /** The start sheet the host reads: the whole Summoner sheet, with its features' saved state. */
  const hostStart = (c: CharacterSheet) => structuredClone(c);

  it('pins the batches of the runtime for the host, with v1\'s resulting circles, Stress and extra Hope dice', async () => {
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
      // v1's resulting circles, Stress and extra Hope dice (summonEntities, retired in task M2) are kept as pinned.
      const expected = pinned.find(item => item.name === name)!.expected;
      expect(expected.stressOn).toBe(1);
      scenarios.push({ name, start: hostStart(two), request, expected });
    }
    if (process.env.UPDATE_J0_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify(scenarios, null, 2)}\n`);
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
  c.features = [{ name: 'Beast Caller', text: '', source: 'Class', automation: structuredClone(BEAST_CALLER) as unknown as V1Automation }];
  expect(syncAutomationState(c)).toBeUndefined();
  const key = c.features[0].instanceId!;
  c.automationState ??= { version: 1, sources: {} };
  c.automationState.sources[key] = { source: { kind: 'feature', name: 'Beast Caller' }, resources: { pack, flock } };
  const source = sheetSources(c).sources[0];
  return { c, source, rule: source.automation.rules.find(item => item.id === 'call')! };
}

describe('J0 reuse: a differently named feature with local resources', () => {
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
      .toEqual(['spent 1 Hope', 'summoned 1 Wolf (Pack)', '1 wolves howl', 'summoned 1 Raven (Flock)']);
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

describe('J0 entity display and entity-change reports', () => {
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

  it('reports created, updated and removed entities by name and shows the held ones on the source row', async () => {
    const c = emptyCharacter('Artificer');
    c.features = [{ name: 'Golem Keeper', text: '', source: 'Class', automation: structuredClone(KEEPER) as unknown as V1Automation }];
    expect(syncAutomationState(c)).toBeUndefined();
    const source = sheetSources(c).sources[0];
    const base = sheetContext(c, { sources: [source] });
    const made = await runRule(base, source, 'make');
    if (made.status !== 'completed') throw new Error(JSON.stringify(made));
    expect(actionReport(base, source, KEEPER.rules[0], made, { actor: 'A' }).lines).toEqual(['added Clay Golem (hp 3, armor 1)']);
    const ctx = { ...base, state: made.state, interactions: { selectEntities: () => ['golem-1'] } };
    const hurt = await runRule(ctx, source, 'hurt');
    if (hurt.status !== 'completed') throw new Error(JSON.stringify(hurt));
    expect(actionReport(ctx, source, KEEPER.rules[1], hurt, { actor: 'A' }).lines).toEqual(['updated Clay Golem: hp 2, armor 1']);
    const dropped = await runRule({ ...ctx, state: hurt.state }, source, 'drop');
    if (dropped.status !== 'completed') throw new Error(JSON.stringify(dropped));
    expect(actionReport({ ...ctx, state: hurt.state }, source, KEEPER.rules[2], dropped, { actor: 'A' }).lines).toEqual(['removed Clay Golem']);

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

describe('J0 summon dialog', () => {
  afterEach(() => { vi.unstubAllGlobals(); });

  it('shows v1\'s rows, status and problems and resolves the entities per pool', async () => {
    const { body } = installFakeDom();
    const request: SummonRequest = { prompt: 'Summon Entities', perAction: 2, total: 8, held: 3, room: 5, pools: [
      { id: 'pool:a', name: 'Fate Spirit', label: 'First Circle', held: 1, space: 7 },
      { id: 'pool:b', name: 'Angel', label: 'Second Circle', held: 2, space: 6 }] };
    const pending = summonDialog(request);
    const dialog = openDialog(body, 'Summon Entities')!;
    expect(dialog.classList.contains('dh-summon')).toBe(true);
    expect(dialog.querySelectorAll('.dh-summon-row span').map(span => span.text()))
      .toEqual(['Fate Spirit - First Circle (1 held)', 'Angel - Second Circle (2 held)']);
    expect(dialog.querySelector('p')!.text()).toBe('Summoning 0 of up to 2 this action; holding 3 of 8 in total.');
    expect(dialog.buttons('Summon')[0].disabled).toBe(true);
    const [first, second] = dialog.querySelectorAll('input');
    first.value = '2'; await first.dispatch('input');
    second.value = '1'; await second.dispatch('input');
    expect(dialog.querySelector('.error')!.text()).toBe('One summon adds at most 2 Entities.');
    expect(dialog.buttons('Summon')[0].disabled).toBe(true);
    second.value = '0'; await second.dispatch('input');
    expect(dialog.querySelector('p')!.text()).toBe('Summoning 2 of up to 2 this action; holding 3 of 8 in total.');
    await dialog.buttons('Summon')[0].click();
    expect(await pending).toEqual({ 'pool:a': 2, 'pool:b': 0 });
  });

  it('resolves undefined when cancelled, and words an unlimited group as v1', async () => {
    const { body } = installFakeDom();
    const pending = summonDialog({ prompt: 'Call', perAction: 1, total: null, held: 0, room: null,
      pools: [{ id: 'local:x/pack', name: 'Wolf', label: 'Pack', held: 0, space: 3 }] });
    const dialog = openDialog(body, 'Call')!;
    expect(dialog.querySelector('p')!.text()).toBe('Summoning 0 of up to 1 this action; holding 0 of Infinity in total.');
    await dialog.buttons('Cancel')[0].click();
    expect(await pending).toBeUndefined();
  });
});
