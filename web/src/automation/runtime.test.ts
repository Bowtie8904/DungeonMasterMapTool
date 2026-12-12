import { describe, expect, it } from 'vitest';
import type { ActorSnapshot } from './evaluate';
import { availableActions, CANCELLED, collectPassive, collectPassiveStats, rollMatches, runRule, watchTransitions, type Interactions,
  type NestedRuns, type RegisteredHandler, type RuntimeContext, type RuntimeResult, type RuntimeSource, type WorkflowState, dieByDie } from './runtime';
import type { Automation, Rule, Signature, Step, Template, Trigger } from './schema';
import { validateCatalog } from './validate';
import { withTexts } from '../test-support/automation-texts';

const traits = { Agility: 2, Strength: 1, Finesse: 0, Instinct: 1, Presence: 0, Knowledge: 3 };
const actor = (id: string, extra: Partial<ActorSnapshot> = {}): ActorSnapshot => ({
  id, name: id[0].toUpperCase() + id.slice(1), level: 3, tier: 2,
  base: { proficiency: 2, spellcast: 3, traits },
  stats: { proficiency: 2, spellcast: 3, evasion: 10, armorScore: 3, majorThreshold: 8, severeThreshold: 15, traits },
  tracks: { hp: { marked: 1, max: 6 }, stress: { marked: 0, max: 6 }, armor: { marked: 0, max: 3 }, hope: { current: 3, max: 6 } },
  effects: [], ...extra,
});

const state = (): WorkflowState => ({
  actors: { hero: actor('hero'), ally: actor('ally', { connected: true }), stranger: actor('stranger') },
  fear: { value: 2, max: 12 }, sources: {}, quantities: { 'item-1': 2 },
});

function dice(...faces: number[]) {
  return (sides: number) => {
    const face = faces.shift();
    if (face === undefined) throw new Error('Out of test dice');
    return Math.min(face, sides);
  };
}

function context(extra: Partial<RuntimeContext> = {}): RuntimeContext {
  let ids = 0;
  return {
    actor: 'hero', character: { class: 'Wizard', subclass: 'School of Knowledge', ancestries: ['Elf'], community: 'Loreborne' },
    queries: { hasFeature: () => false, hasSheetFeature: () => false, hasCard: () => false, inLoadout: () => false, equipped: () => false,
      loadoutCount: () => 0, cardCount: () => 0, weaponDie: () => 0 },
    state: state(), createId: () => `effect-${++ids}`, ...extra,
  };
}

const signatures = (handlers: Record<string, RegisteredHandler> = {}) =>
  Object.fromEntries(Object.entries(handlers).map(([id, handler]) => [id, handler.signature]));

/** A source whose automation passed static validation, unless `raw` deliberately bypasses it. */
function source(automation: Automation, options: { raw?: boolean; templates?: Template[]; handlers?: Record<string, RegisteredHandler>;
  category?: 'classes' | 'items'; key?: string } = {}): RuntimeSource {
  const category = options.category ?? 'classes';
  // The rules carry their required texts, as the source "Source" shows them.
  withTexts(automation, 'Source');
  if (!options.raw)
    validateCatalog({ format: 'dmmap-daggerheart', version: 2, category, entries: [{ id: 'src', name: 'Source', automation }] },
      { templates: options.templates, handlers: signatures(options.handlers) });
  return { key: options.key ?? (category === 'items' ? 'item-1' : 'src-1'), kind: category === 'items' ? 'item' : 'feature',
    id: 'src', name: 'Source', category, automation, inventory: category === 'items' };
}

const action = (steps: Step[], extra: Partial<Rule> = {}): Rule => ({ id: 'act', trigger: { type: 'action' }, label: 'Act', steps, ...extra });
const passive = (steps: Step[], id = 'setup'): Rule => ({ id, trigger: { type: 'passive' }, steps });
const expr = (text: string) => ({ expr: text });

function completed(result: RuntimeResult) {
  if (result.status !== 'completed') throw new Error(`Expected completion, got ${JSON.stringify(result)}`);
  return result;
}
function failed(result: RuntimeResult) {
  if (result.status !== 'failed') throw new Error(`Expected failure, got ${JSON.stringify(result)}`);
  return result.diagnostics[0];
}

describe('v2 runtime: conditions, ordering and named outputs', () => {
  it('skips a rule whose condition is false and runs it when true', async () => {
    const src = source({ rules: [action([{ type: 'report', text: 'ran' }], { condition: expr('actor.tracks.hope.current >= 4') })] });
    expect(await runRule(context(), src, 'act')).toEqual({ status: 'skipped', reason: 'The rule condition is false' });
    const ctx = context();
    ctx.state.actors.hero.tracks.hope.current = 4;
    expect(completed(await runRule(ctx, src, 'act')).reports).toEqual(['ran']);
  });

  it('runs steps in order against staged state and returns named results without mutating the input', async () => {
    const src = source({ rules: [action([
      { type: 'spend', resource: { track: 'hope' }, amount: 2 },
      { type: 'let', value: expr('actor.tracks.hope.current'), as: 'left' },
      { type: 'change', resource: { track: 'stress' }, operation: 'mark', amount: 1, as: 'marked' },
      { type: 'report', text: '{left} Hope left, {marked} Stress', values: { left: expr('results.left'), marked: expr('results.marked') } },
    ])] });
    const ctx = context();
    const before = structuredClone(ctx.state);
    const result = completed(await runRule(ctx, src, 'act'));
    expect(result.results).toEqual({ left: 1, marked: 1 });
    expect(result.reports).toEqual(['1 Hope left, 1 Stress']);
    expect(result.state.actors.hero.tracks.hope.current).toBe(1);
    expect(result.state.actors.hero.tracks.stress.marked).toBe(1);
    expect(result.operations.map(operation => operation.type)).toEqual(['spend', 'change', 'report']);
    expect(ctx.state).toEqual(before);
  });

  it('reads before-roll modifiers from an optional pre-payment snapshot without changing staged costs', async () => {
    const src = source({ rules: [
      passive([{ type: 'resource', id: 'tide', label: 'Tide', initial: 3 }]),
      { id: 'roll', label: 'Roll', trigger: { type: 'roll', phase: 'before', on: 'any', activation: 'optional' },
        steps: [{ type: 'spend', resource: { resource: 'tide' }, amount: 1 },
          { type: 'rollModifier', value: expr('resources.tide + actor.tracks.hope.current + gm.fear') },
          { type: 'let', value: expr('resources.tide'), as: 'remaining' }] },
    ] });
    const snapshot = state();
    snapshot.sources['src-1'] = { source: { kind: 'feature', name: 'Source' }, resources: { tide: 3 } };
    const staged = structuredClone(snapshot);
    staged.sources['src-1'].resources!.tide = 2;
    staged.actors.hero.tracks.hope.current = 1;
    staged.fear.value = 0;
    const event = { roll: { kind: 'action', tags: ['action'], weapon: false, magic: false } };
    const result = completed(await runRule(context({ state: staged, rollSnapshot: snapshot }), src, 'roll', event));
    expect(result.operations).toContainEqual(expect.objectContaining({ type: 'rollModifier', value: 8 }));
    expect(result.results.remaining).toBe(1);
    expect(result.state.sources['src-1'].resources!.tide).toBe(1);
    expect(snapshot.sources['src-1'].resources!.tide).toBe(3);
  });

  it('fails an unpayable cost without partial state', async () => {
    const src = source({ rules: [action([
      { type: 'change', resource: { track: 'stress' }, operation: 'mark', amount: 1 },
      { type: 'spend', resource: { track: 'hope' }, amount: 4 },
    ])] });
    const ctx = context();
    const before = structuredClone(ctx.state);
    // The amount is a structured field; the message is display text that no code parses.
    expect(failed(await runRule(ctx, src, 'act'))).toMatchObject({ path: '/rules/0/steps/1', code: 'unpayable', source: 'src-1',
      message: 'Cannot pay 4 hope: only 3 available', amount: 4 });
    expect(ctx.state).toEqual(before);
  });

  it('reports invalid and duplicate references at their JSON Pointer', async () => {
    const missing = source({ rules: [action([{ type: 'let', value: expr('results.nope + 1'), as: 'x' }])] }, { raw: true });
    expect(failed(await runRule(context(), missing, 'act'))).toMatchObject({ path: '/rules/0/steps/0/value', code: 'reference' });
    const duplicate = source({ rules: [action([{ type: 'let', value: 1, as: 'x' }, { type: 'let', value: 2, as: 'x' }])] }, { raw: true });
    expect(failed(await runRule(context(), duplicate, 'act'))).toMatchObject({ path: '/rules/0/steps/1/as', code: 'duplicate' });
    const noOutput = source({ rules: [action([{ type: 'spend', resource: { track: 'hope' }, amount: 1, as: 'x' } as unknown as Step])] }, { raw: true });
    expect(failed(await runRule(context(), noOutput, 'act'))).toMatchObject({ code: 'output' });
    expect(failed(await runRule(context(), missing, 'nope'))).toMatchObject({ code: 'reference', message: '"Source" has no rule "nope"' });
  });

  it('rejects malformed values and unsupported operations instead of defaulting', async () => {
    const fractional = source({ rules: [action([{ type: 'spend', resource: { track: 'hope' }, amount: expr('1 / 2') }])] });
    expect(failed(await runRule(context(), fractional, 'act'))).toMatchObject({ path: '/rules/0/steps/0/amount', code: 'range' });
    const unknown = source({ rules: [action([{ type: 'teleport' } as unknown as Step])] }, { raw: true });
    expect(failed(await runRule(context(), unknown, 'act'))).toMatchObject({ code: 'unsupported', message: 'Unsupported step type "teleport"' });
    const wrongContext = source({ rules: [action([{ type: 'modify', stat: 'evasion', value: 1 }])] }, { raw: true });
    expect(failed(await runRule(context(), wrongContext, 'act'))).toMatchObject({ code: 'context', message: 'modify requires a passive rule' });
    const missingActor = context();
    missingActor.actor = 'ghost';
    expect(failed(await runRule(missingActor, fractional, 'act'))).toMatchObject({ code: 'reference' });
  });
});

describe('v2 runtime: branches, iteration and aggregation', () => {
  it('runs one branch and keeps branch-local results from escaping', async () => {
    const steps: Step[] = [
      { type: 'branch', condition: expr('gm.fear > 1'), then: [{ type: 'let', value: 'then', as: 'inner' },
        { type: 'report', text: '{v}', values: { v: expr('results.inner') } }], else: [{ type: 'report', text: 'else' }] },
    ];
    expect(completed(await runRule(context(), source({ rules: [action(steps)] }), 'act')).reports).toEqual(['then']);
    const low = context();
    low.state.fear.value = 0;
    expect(completed(await runRule(low, source({ rules: [action(steps)] }), 'act')).reports).toEqual(['else']);
    const escaped = source({ rules: [action([...steps, { type: 'let', value: expr('results.inner'), as: 'out' }])] }, { raw: true });
    expect(failed(await runRule(context(), escaped, 'act'))).toMatchObject({ path: '/rules/0/steps/1/value', code: 'reference' });
  });

  it('collects bounded iteration results and aggregates them', async () => {
    const src = source({ rules: [action([
      { type: 'let', value: [1, 2, 3], as: 'numbers' },
      { type: 'forEach', collection: expr('results.numbers'), item: 'n', maxIterations: 3,
        steps: [{ type: 'let', value: expr('locals.n * 2'), as: 'doubled' }], collect: expr('results.doubled'), as: 'all' },
      { type: 'let', value: expr('sum(results.all) + maxOf(results.all, 0)'), as: 'total' },
    ])] });
    expect(completed(await runRule(context(), src, 'act')).results).toMatchObject({ all: [2, 4, 6], total: 18 });
  });

  it('fails rather than truncating a collection that exceeds maxIterations', async () => {
    const src = source({ rules: [action([
      { type: 'let', value: [1, 2, 3], as: 'numbers' },
      { type: 'forEach', collection: expr('results.numbers'), item: 'n', maxIterations: 2, steps: [{ type: 'report', text: 'x' }] },
    ])] });
    expect(failed(await runRule(context(), src, 'act'))).toMatchObject({ path: '/rules/0/steps/1/collection', code: 'limit',
      message: 'The collection has 3 items, more than maxIterations 2' });
  });

  it('rejects shadowing an outer iteration item', async () => {
    const src = source({ rules: [action([{ type: 'let', value: [1], as: 'xs' },
      { type: 'forEach', collection: expr('results.xs'), item: 'n', maxIterations: 1, steps: [
        { type: 'forEach', collection: expr('results.xs'), item: 'n', maxIterations: 1, steps: [] }] }])] }, { raw: true });
    expect(failed(await runRule(context(), src, 'act'))).toMatchObject({ code: 'duplicate', path: '/rules/0/steps/1/steps/0/item' });
  });
});

describe('v2 runtime: templates and registered handlers', () => {
  const templates: Template[] = [
    { id: 'double', parameters: { n: 'number' }, steps: [], returns: { type: 'number', value: expr('params.n * 2') } },
    { id: 'quad', parameters: { n: 'number', note: { optional: 'string' } },
      steps: [{ type: 'call', template: 'double', args: { n: expr('params.n') }, as: 'once' },
        { type: 'call', template: 'double', args: { n: expr('results.once') }, as: 'twice' }],
      returns: { type: 'number', value: expr('results.twice') } },
  ];

  it('composes parameterized templates with typed returns and absent optionals', async () => {
    const src = source({ rules: [action([{ type: 'call', template: 'quad', args: { n: 3 }, as: 'out' }])] }, { templates });
    expect(completed(await runRule(context({ templates }), src, 'act')).results).toEqual({ out: 12 });
  });

  it('reports template argument errors with the call chain', async () => {
    const src = source({ rules: [action([{ type: 'call', template: 'quad', args: { n: 'three' }, as: 'out' }])] }, { raw: true });
    expect(failed(await runRule(context({ templates }), src, 'act'))).toMatchObject({ path: '/rules/0/steps/0/args/n', code: 'type' });
    const extra = source({ rules: [action([{ type: 'call', template: 'double', args: { n: 1, m: 2 } }])] }, { raw: true });
    expect(failed(await runRule(context({ templates }), extra, 'act'))).toMatchObject({ code: 'argument', path: '/rules/0/steps/0/args/m' });
    const missing = source({ rules: [action([{ type: 'call', template: 'double', args: {} }])] }, { raw: true });
    expect(failed(await runRule(context({ templates }), missing, 'act'))).toMatchObject({ code: 'argument', message: 'Missing argument "n" for template "double"' });
    const unknown = source({ rules: [action([{ type: 'call', template: 'nope', args: {} }])] }, { raw: true });
    expect(failed(await runRule(context({ templates }), unknown, 'act'))).toMatchObject({ code: 'reference' });
  });

  it('isolates template scope and rejects cycles', async () => {
    const leaky: Template[] = [{ id: 'leak', parameters: {}, steps: [{ type: 'let', value: expr('results.secret'), as: 'x' }] }];
    const src = source({ rules: [action([{ type: 'let', value: 1, as: 'secret' }, { type: 'call', template: 'leak', args: {} }])] }, { raw: true });
    expect(failed(await runRule(context({ templates: leaky }), src, 'act')))
      .toMatchObject({ path: '/templates/leak/steps/0/value', code: 'reference', calls: ['leak'] });
    const cyclic: Template[] = [
      { id: 'a', parameters: {}, steps: [{ type: 'call', template: 'b', args: {} }] },
      { id: 'b', parameters: {}, steps: [{ type: 'call', template: 'a', args: {} }] },
    ];
    const caller = source({ rules: [action([{ type: 'call', template: 'a', args: {} }])] }, { raw: true });
    expect(failed(await runRule(context({ templates: cyclic }), caller, 'act')))
      .toMatchObject({ code: 'cycle', message: 'Template cycle: a -> b -> a', calls: ['a', 'b'] });
    expect(failed(await runRule(context({ templates: [...cyclic, cyclic[0]] }), caller, 'act'))).toMatchObject({ code: 'duplicate' });
  });

  const handlers: Record<string, RegisteredHandler> = {
    scale: {
      signature: { parameters: { n: 'number', by: { optional: 'number' } }, output: 'number' } satisfies Signature,
      run: (args, api) => {
        api.emit({ type: 'scaled', source: api.source.key });
        const by = args.by as { present: boolean; value?: number };
        return (args.n as number) * (by.present ? by.value! : 10);
      },
    },
    wrong: { signature: { parameters: {}, output: 'number' }, run: () => 'nope' },
    silent: { signature: { parameters: {} }, run: () => 5 },
    broken: { signature: { parameters: {} }, run: () => { throw new Error('boom'); } },
    greedy: { signature: { parameters: {} }, run: (_args, api) => { api.consume(20000); return undefined; } },
  };

  it('runs generic registered handlers through their typed signatures', async () => {
    const src = source({ rules: [action([{ type: 'handler', handler: 'scale', args: { n: 2 }, as: 'out' }])] }, { handlers });
    const result = completed(await runRule(context({ handlers }), src, 'act'));
    expect(result.results).toEqual({ out: 20 });
    expect(result.operations).toEqual([{ type: 'scaled', source: 'src-1' }]);
  });

  it('rejects unregistered handlers, bad arguments, mismatched outputs, failures and budget abuse', async () => {
    const run = (step: Step) => runRule(context({ handlers }), source({ rules: [action([step])] }, { raw: true }), 'act');
    expect(failed(await run({ type: 'handler', handler: 'missing', args: {} }))).toMatchObject({ code: 'handler', message: 'No registered handler "missing"' });
    expect(failed(await run({ type: 'handler', handler: 'scale', args: { n: true } }))).toMatchObject({ code: 'type', path: '/rules/0/steps/0/args/n' });
    expect(failed(await run({ type: 'handler', handler: 'wrong', args: {}, as: 'x' }))).toMatchObject({ code: 'type' });
    expect(failed(await run({ type: 'handler', handler: 'silent', args: {} }))).toMatchObject({ code: 'handler', message: expect.stringContaining('declares no output') });
    expect(failed(await run({ type: 'handler', handler: 'broken', args: {} }))).toMatchObject({ code: 'handler', message: 'Handler "broken" failed: boom' });
    expect(failed(await run({ type: 'handler', handler: 'greedy', args: {} }))).toMatchObject({ code: 'limit' });
  });
});

describe('v2 runtime: interactions', () => {
  const chooser = (answer: unknown): Interactions => ({ choose: () => answer as readonly string[] });
  const choice: Step = { type: 'choose', prompt: 'Pick', options: [{ id: 'a', label: 'A' }, { id: 'b', label: 'B' },
    { id: 'c', label: 'C', condition: expr('gm.fear > 5') }], min: 1, max: 2, as: 'picked' };

  it('offers only eligible options and validates the answer', async () => {
    let offered: string[] = [];
    const interactions: Interactions = { choose: request => { offered = request.options.map(option => option.id); return ['b']; } };
    const src = source({ rules: [action([choice])] });
    expect(completed(await runRule(context({ interactions }), src, 'act')).results).toEqual({ picked: ['b'] });
    expect(offered).toEqual(['a', 'b']);
    for (const answer of [['z'], ['a', 'a'], [], ['a', 'b', 'c'], 'a'])
      expect(failed(await runRule(context({ interactions: chooser(answer) }), src, 'act'))).toMatchObject({ code: 'interaction' });
    expect(failed(await runRule(context(), src, 'act'))).toMatchObject({ code: 'interaction',
      message: 'This workflow needs a "choose" interaction, but none is available here' });
  });

  it('cancels without state when the user cancels', async () => {
    const src = source({ rules: [action([{ type: 'spend', resource: { track: 'hope' }, amount: 1 }, choice])] });
    const ctx = context({ interactions: { choose: async (): Promise<typeof CANCELLED> => CANCELLED } });
    const before = structuredClone(ctx.state);
    expect(await runRule(ctx, src, 'act')).toEqual({ status: 'cancelled', path: '/rules/0/steps/1' });
    expect(ctx.state).toEqual(before);
  });

  it('selects connected targets with filters and bounds', async () => {
    let candidates: string[] = [];
    const interactions: Interactions = { selectTargets: request => { candidates = request.candidates.map(item => item.id); return ['ally']; } };
    const src = source({ rules: [action([{ type: 'selectTargets', prompt: 'Who?', from: 'connectedParty', includeSelf: false,
      min: 1, max: 1, filter: expr('candidate.tracks.hp.available > 0'), as: 'targets' },
    { type: 'forEach', collection: expr('results.targets'), item: 't', maxIterations: 1, steps: [
      { type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: 1, target: expr('locals.t') }] }])] });
    const result = completed(await runRule(context({ interactions }), src, 'act'));
    expect(candidates).toEqual(['ally']);
    expect(result.state.actors.ally.tracks.hope.current).toBe(4);
    const none = context({ interactions });
    none.state.actors.ally.connected = false;
    expect(failed(await runRule(none, src, 'act'))).toMatchObject({ code: 'unavailable' });
  });

  it('enforces expression maxima against maxLimit and validates amounts', async () => {
    const src = (max: number | { expr: string }) => source({ rules: [action([{ type: 'requestAmount', prompt: 'How many?', min: 1,
      max, maxLimit: 5, as: 'n' }])] }, { raw: true });
    const answer = (n: unknown): Interactions => ({ requestAmount: () => n as number });
    expect(completed(await runRule(context({ interactions: answer(3) }), src(expr('actor.tracks.hope.current')), 'act')).results).toEqual({ n: 3 });
    expect(failed(await runRule(context({ interactions: answer(4) }), src(expr('actor.tracks.hope.current')), 'act'))).toMatchObject({ code: 'interaction' });
    expect(failed(await runRule(context({ interactions: answer(1) }), src(expr('actor.tracks.hope.current + 9')), 'act')))
      .toMatchObject({ code: 'limit', path: '/rules/0/steps/0/max' });
    expect(failed(await runRule(context({ interactions: answer(1.5) }), src(3), 'act'))).toMatchObject({ code: 'interaction' });
  });

  it('validates requested roll data', async () => {
    const src = source({ rules: [action([{ type: 'requestRoll', trait: 'Agility', difficulty: 12, as: 'r' },
      { type: 'let', value: expr('results.r.total'), as: 'total' }])] });
    const roll = { kind: 'action', tags: [], weapon: false, magic: false, total: 14, hasDuality: true, hope: 8, fear: 4,
      critical: false, outcome: 'hope', successKnown: true, success: true, difficulty: 12,
      dice: [{ face: 8, sides: 12, kept: true, source: 'Duality', pool: 'hope' }] };
    expect(completed(await runRule(context({ interactions: { requestRoll: () => roll } }), src, 'act')).results.total).toBe(14);
    expect(failed(await runRule(context({ interactions: { requestRoll: () => ({ ...roll, total: 'x' }) } }), src, 'act')))
      .toMatchObject({ code: 'value', message: 'Requested roll: total must be a finite number' });
  });

  it('lets runs made inside a requested roll start from the staged state and join the run', async () => {
    const src = source({ rules: [action([{ type: 'spend', resource: { track: 'hope' }, amount: 1 },
      { type: 'requestRoll', trait: 'Agility', as: 'r' }, { type: 'spend', resource: { track: 'hope' }, amount: 1 }])] });
    const roll = { kind: 'action', tags: [], weapon: false, magic: false, total: 14, hasDuality: true, hope: 8, fear: 4,
      critical: false, outcome: 'hope', successKnown: true, success: false, difficulty: 0, dice: [] };
    let late: NestedRuns | undefined;
    const result = completed(await runRule(context({ interactions: { requestRoll: (_request, nested) => {
      const start = nested!.state();
      expect(start.actors.hero.tracks.hope.current).toBe(2);
      start.actors.hero.tracks.hope.current = 1;
      nested!.join(start, [{ type: 'spend', resource: { resource: { actor: 'hero', track: 'hope' } }, amount: 1, before: 2, after: 1 }]);
      expect(nested!.state().actors.hero.tracks.hope.current).toBe(1);
      late = nested;
      return roll;
    } } }), src, 'act'));
    expect(result.operations.filter(op => op.type === 'spend').map(op => [op.before, op.after])).toEqual([[3, 2], [2, 1], [1, 0]]);
    expect(result.operations.map(op => op.type)).toEqual(['spend', 'spend', 'requestRoll', 'spend']);
    expect(() => late!.join(late!.state(), [])).toThrow('only while its roll is pending');
    const lost = completed(await runRule(context({ interactions: { requestRoll: (_request, nested) => {
      expect(() => nested!.join({ ...nested!.state(), actors: {} }, [])).toThrow('acting actor');
      return roll;
    } } }), src, 'act'));
    expect(lost.operations.filter(op => op.type === 'spend')).toHaveLength(2);
  });

  it('runs requestRoll only in action rules, also when a template reaches it from a roll rule', async () => {
    const templates: Template[] = [{ id: 'ask', parameters: {}, steps: [{ type: 'requestRoll', trait: 'Agility', as: 'r' }] }];
    const requestRoll = () => { throw new Error('must not be asked'); };
    for (const trigger of [{ type: 'roll', phase: 'before', on: 'action', activation: 'optional' },
      { type: 'roll', phase: 'after', on: 'action', activation: 'optional' }] as Trigger[]) {
      const src = source({ rules: [{ id: 'act', label: 'Act', trigger, steps: [{ type: 'call', template: 'ask', args: {} }] }] }, { templates });
      const event = { roll: { kind: 'action', tags: [], weapon: false, magic: false, weaponName: '', weaponRange: '', ownWeapon: false,
        damageSource: '', spellCard: '', spellDomain: '', total: 10, hasDuality: true, hope: 6, fear: 4, critical: false, outcome: 'hope',
        successKnown: false, success: false, difficulty: 0, dice: [] } };
      const roll = trigger.type === 'roll' && trigger.phase === 'before' ? { roll: { kind: 'action', tags: [], weapon: false, magic: false,
        weaponName: '', weaponRange: '', ownWeapon: false, damageSource: '', spellCard: '', spellDomain: '' } } : event;
      expect(failed(await runRule(context({ templates, interactions: { requestRoll } }), src, 'act', roll as never)))
        .toMatchObject({ message: 'requestRoll can only run in an action rule' });
    }
  });

  it('offers only party members with a snapshot, marked connected by the party; identity-only members stay hidden (K)', async () => {
    const pick = source({ rules: [action([{ type: 'selectTargets', prompt: 'Who?', from: 'connectedParty', includeSelf: false,
      min: 1, max: 1, as: 'who' }, { type: 'forEach', collection: expr('results.who'), item: 't', maxIterations: 1, steps: [
        { type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: 1, target: expr('locals.t') }] }])] });
    const offered: string[][] = [];
    const interactions: Interactions = { selectTargets: request => {
      offered.push(request.candidates.map(item => `${item.id}:${item.name}`));
      return [request.candidates.at(-1)!.id];
    } };
    const party = [{ id: 'stranger', name: 'Stranger', connected: true }, { id: 'remote', name: 'Remote', connected: true },
      { id: 'away', name: 'Away', connected: false }];
    const result = completed(await runRule(context({ interactions, party }), pick, 'act'));
    expect(offered[0]).toEqual(['ally:Ally', 'stranger:Stranger']);
    expect(result.state.actors.stranger.tracks.hope.current).toBe(4);
  });
});

describe('v2 runtime: source state', () => {
  const declarations = passive([
    { type: 'resource', id: 'charge', label: 'Charge', initial: 2, max: 3 },
    { type: 'counter', id: 'daily', max: 1, per: 'longRest' },
    { type: 'state', id: 'stance', valueType: { enum: ['calm', 'fury'] }, initial: 'calm' },
  ]);

  it('clamps gains to room, fails overspending and persists declared resources', async () => {
    const src = source({ rules: [declarations, action([
      { type: 'change', resource: { resource: 'charge' }, operation: 'gain', amount: 5, as: 'gained' },
      { type: 'let', value: expr('resources.charge'), as: 'now' },
    ]), action([{ type: 'spend', resource: { resource: 'charge' }, amount: 4 }], { id: 'overspend' })] });
    const result = completed(await runRule(context(), src, 'act'));
    expect(result.results).toEqual({ gained: 1, now: 3 });
    expect(result.state.sources['src-1']).toEqual({ source: { kind: 'feature', name: 'Source' }, resources: { charge: 3 } });
    expect(failed(await runRule(context(), src, 'overspend'))).toMatchObject({ code: 'unpayable', message: 'Cannot pay 4 charge: only 2 available' });
  });

  it('limits counter uses across committed runs and writes declared state', async () => {
    const src = source({ rules: [declarations, action([{ type: 'use', counter: 'daily' },
      { type: 'setState', state: 'stance', value: 'fury' }, { type: 'let', value: expr('state.stance'), as: 'stance' }])] });
    const first = completed(await runRule(context(), src, 'act'));
    expect(first.results).toEqual({ stance: 'fury' });
    expect(first.state.sources['src-1'].counters).toEqual({ daily: { used: 1, per: 'longRest' } });
    expect(failed(await runRule(context({ state: first.state }), src, 'act')))
      .toMatchObject({ code: 'exhausted', message: '"daily" has no uses left (1 of 1 used)' });
    const invalid = source({ rules: [declarations, action([{ type: 'setState', state: 'stance', value: 'sleepy' }])] }, { raw: true });
    expect(failed(await runRule(context(), invalid, 'act'))).toMatchObject({ code: 'type', path: '/rules/1/steps/0/value' });
  });

  it('consumes items only from inventory sources', async () => {
    const item = source({ rules: [action([{ type: 'consumeItem', amount: 1 }])] }, { category: 'items' });
    const result = completed(await runRule(context(), item, 'act'));
    expect(result.state.quantities['item-1']).toBe(1);
    expect(failed(await runRule(context({ state: result.state }), source({ rules: [action([{ type: 'consumeItem', amount: 2 }])] },
      { category: 'items' }), 'act'))).toMatchObject({ code: 'inventory', message: 'Cannot consume 2; only 1 left' });
    const feature = source({ rules: [action([{ type: 'consumeItem', amount: 1 }])] }, { raw: true });
    expect(failed(await runRule(context(), feature, 'act'))).toMatchObject({ code: 'context' });
  });

  it('emits a gained item for the host in an action rule only', async () => {
    const item = source({ rules: [action([{ type: 'gainItem', item: 'Test Draught' }])] }, { category: 'items' });
    const result = completed(await runRule(context(), item, 'act'));
    expect(result.operations).toEqual([{ type: 'gainItem', source: 'item-1', item: 'Test Draught' }]);
    const afterRoll = source({ rules: [{ id: 'act', trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'optional' },
      label: 'Act', steps: [{ type: 'gainItem', item: 'Test Draught' }] }] }, { category: 'items', raw: true });
    const event = { roll: { kind: 'action', tags: [], weapon: false, magic: false, weaponName: '', weaponRange: '', ownWeapon: false,
      damageSource: '', spellCard: '', spellDomain: '', total: 10, hasDuality: true, hope: 6, fear: 4, critical: false, outcome: 'hope',
      successKnown: false, success: false, difficulty: 0, dice: [] } };
    expect(failed(await runRule(context(), afterRoll, 'act', event as never)))
      .toMatchObject({ code: 'context', message: 'gainItem requires an action rule' });
  });

  it('creates, updates and removes source entities and replaces mode effects', async () => {
    const src = source({ rules: [action([
      { type: 'createEntity', kind: 'minion', name: 'Imp', stats: { hp: 3 }, as: 'first' },
      { type: 'createEntity', kind: 'minion', name: 'Imp', stats: { hp: 3 }, as: 'second' },
      { type: 'updateEntity', entity: expr('results.first'), operation: 'add', stats: { hp: -1 } },
      { type: 'removeEntity', entity: expr('results.second') },
      { type: 'let', value: expr('count(entities.minion)'), as: 'left' },
      { type: 'let', value: expr('entityStat(results.first, "hp")'), as: 'hp' },
      { type: 'setMode', group: 'form', mode: 'bear', effect: { key: 'bear', name: 'Bear', kind: 'buff', duration: 'manual', stacking: 'stack' } },
      { type: 'setMode', group: 'form', mode: 'wolf', effect: { key: 'wolf', name: 'Wolf', kind: 'buff', duration: 'manual', stacking: 'stack' } },
      { type: 'let', value: expr('modes.form'), as: 'mode' },
    ])] });
    const result = completed(await runRule(context(), src, 'act'));
    expect(result.results).toMatchObject({ left: 1, hp: 2, mode: 'wolf', first: { entity: { source: 'src-1', id: 'minion-1' } } });
    expect(result.state.sources['src-1'].entities).toEqual([{ id: 'minion-1', kind: 'minion', name: 'Imp', stats: { hp: 2 } }]);
    expect(result.state.sources['src-1'].modes).toEqual({ form: { mode: 'wolf', effect: 'effect-2' } });
    expect(result.state.actors.hero.effects).toEqual([{ id: 'effect-2', key: 'wolf', source: 'src-1' }]);
    expect(result.operations.filter(operation => operation.type === 'removeEffect'))
      .toEqual([{ type: 'removeEffect', holder: 'hero', id: 'effect-1', key: 'bear', reason: 'mode changed' }]);
  });

  it('applies effects with evaluated bindings and stacking rules', async () => {
    const effect = { key: 'ward', name: 'Ward', kind: 'buff' as const, duration: 'scene' as const, stacking: 'replaceKey' as const,
      bindings: { amount: expr('actor.tier') } };
    const src = source({ rules: [action([{ type: 'applyEffect', effect, as: 'first' }, { type: 'applyEffect', effect, as: 'second' },
      { type: 'let', value: expr('hasEffect("ward")'), as: 'has' }])] });
    const result = completed(await runRule(context(), src, 'act'));
    expect(result.results.has).toBe(true);
    // The staged instance carries its evaluated bindings, which effectParam reads.
    expect(result.state.actors.hero.effects).toEqual([{ id: 'effect-2', key: 'ward', source: 'src-1', params: { amount: 2 } }]);
    expect(result.operations[0]).toMatchObject({ type: 'applyEffect', holder: 'hero', params: { amount: 2 } });
    expect(result.operations[0].effect).not.toHaveProperty('bindings');
  });
});

describe('v2 runtime: dice, tables and reports', () => {
  it('rolls with an injectable die, edits selected dice and keeps provenance', async () => {
    const src = source({ rules: [action([
      { type: 'roll', dice: { count: 3, sides: 6, bonus: 1 }, as: 'r' },
      { type: 'editDice', roll: expr('results.r'), operation: 'remove', where: expr('die.face == 1'), as: 'edited' },
      { type: 'editDice', roll: expr('results.edited'), operation: 'set', where: expr('die.face == 5'), value: 6, as: 'set' },
      { type: 'let', value: expr('results.r.total'), as: 'before' },
      { type: 'let', value: expr('results.edited.total'), as: 'after' },
      { type: 'let', value: expr('results.set.total'), as: 'final' },
    ])] });
    const result = completed(await runRule(context({ rollDice: dieByDie(dice(1, 5, 6)) }), src, 'act'));
    expect(result.results).toMatchObject({ before: 13, after: 12, final: 13 });
    expect((result.results.set as { roll: { dice: unknown[] } }).roll.dice).toEqual([
      { face: 1, sides: 6, kept: false, source: 'Source', pool: 'dice' },
      { face: 6, sides: 6, kept: true, source: 'Source', pool: 'dice' },
      { face: 6, sides: 6, kept: true, source: 'Source', pool: 'dice' },
    ]);
    const outOfRange = source({ rules: [action([{ type: 'roll', dice: { count: 1, sides: 6 }, as: 'r' },
      { type: 'editDice', roll: expr('results.r'), operation: 'set', where: true, value: 7 }])] });
    expect(failed(await runRule(context({ rollDice: dieByDie(dice(2)) }), outOfRange, 'act'))).toMatchObject({ code: 'range' });
    expect(failed(await runRule(context({ rollDice: dieByDie(() => 9) }), source({ rules: [action([{ type: 'roll', dice: { count: 1, sides: 6 }, as: 'r' }])] }), 'act')))
      .toMatchObject({ code: 'dice', message: 'The die roller returned 9 for a d6' });
  });

  it('multiplies damage dice by proficiency', async () => {
    const src = source({ rules: [action([{ type: 'damageRoll', dice: { count: 1, sides: 8 }, proficiency: true, as: 'd' },
      { type: 'let', value: expr('count(results.d.dice)'), as: 'n' }])] });
    expect(completed(await runRule(context({ rollDice: dieByDie(dice(3, 4)) }), src, 'act')).results.n).toBe(2);
  });

  it('runs the matching table outcome and fails on gaps', async () => {
    const src = source({ rules: [action([{ type: 'table', dice: { count: 1, sides: 4 }, as: 't', outcomes: [
      { min: 1, max: 2, text: 'Low', steps: [{ type: 'report', text: 'low' }] }, { min: 3, text: 'Three' }] }])] });
    const result = completed(await runRule(context({ rollDice: dieByDie(dice(2)) }), src, 'act'));
    expect(result.reports).toEqual(['low']);
    expect(result.results).toEqual({ t: 2 });
    expect(failed(await runRule(context({ rollDice: dieByDie(dice(4)) }), src, 'act'))).toMatchObject({ code: 'table',
      message: 'No table outcome covers the result 4' });
  });

  it('requires every report placeholder and scalar values or arrays of them', async () => {
    const missing = source({ rules: [action([{ type: 'report', text: 'Gain {n}' }])] }, { raw: true });
    expect(failed(await runRule(context(), missing, 'act'))).toMatchObject({ code: 'text', message: 'Missing report value "{n}"' });
    const nonScalar = source({ rules: [action([{ type: 'report', text: '{n}', values: { n: [[1]] } }])] }, { raw: true });
    expect(failed(await runRule(context(), nonScalar, 'act'))).toMatchObject({ code: 'type' });
    // An array of scalars is listed as its items joined by ", ".
    const list = source({ rules: [action([{ type: 'report', text: '[{n}]', values: { n: [3, 5] } }])] }, { raw: true });
    const result = await runRule(context(), list, 'act');
    expect(result).toMatchObject({ status: 'completed', reports: ['[3, 5]'] });
  });
});

describe('v2 runtime: termination and resource bounds', () => {
  const thousand = Array.from({ length: 1000 }, (_, i) => i);

  it('stops a workflow that exceeds the expanded-step budget', async () => {
    const src = source({ rules: [action([{ type: 'let', value: thousand, as: 'xs' },
      { type: 'forEach', collection: expr('results.xs'), item: 'a', maxIterations: 1000, steps: [
        { type: 'forEach', collection: expr('results.xs'), item: 'b', maxIterations: 1000, steps: [{ type: 'let', value: 1, as: 'x' }] }] }])] },
    { raw: true });
    expect(failed(await runRule(context(), src, 'act'))).toMatchObject({ code: 'limit', message: 'Workflow executed more than 10000 steps' });
  });

  it('stops a workflow that exceeds the nesting depth', async () => {
    let steps: Step[] = [{ type: 'report', text: 'deep' }];
    for (let i = 0; i < 40; i++) steps = [{ type: 'branch', condition: true, then: steps }];
    const src = source({ rules: [action(steps)] }, { raw: true });
    expect(failed(await runRule(context(), src, 'act'))).toMatchObject({ code: 'limit', message: 'Workflow depth exceeds 32' });
  });

  it('bounds dice counts and iteration caps', async () => {
    const tooMany = source({ rules: [action([{ type: 'roll', dice: { count: expr('1000 + actor.level'), sides: 6 }, as: 'r' }])] });
    expect(failed(await runRule(context(), tooMany, 'act'))).toMatchObject({ code: 'range', path: '/rules/0/steps/0/dice/count' });
    const cap = source({ rules: [action([{ type: 'let', value: [1], as: 'xs' },
      { type: 'forEach', collection: expr('results.xs'), item: 'x', maxIterations: 5000, steps: [] }])] }, { raw: true });
    expect(failed(await runRule(context(), cap, 'act'))).toMatchObject({ code: 'limit', path: '/rules/0/steps/1/maxIterations' });
  });
});

describe('v2 runtime: triggers and events', () => {
  const rollData = { kind: 'action', tags: ['trait:Agility'], weapon: false, magic: false, total: 9, hasDuality: true, hope: 3, fear: 6,
    critical: false, outcome: 'fear', successKnown: false, success: false, difficulty: 0, dice: [] };

  it('exposes typed event data and rejects malformed or unexpected events', async () => {
    const afterRoll = source({ rules: [{ id: 'r', label: 'Gap', trigger: { type: 'roll', phase: 'after', on: 'duality', activation: 'optional' },
      steps: [{ type: 'let', value: expr('event.roll.fear - event.roll.hope'), as: 'gap' }] }] });
    expect(completed(await runRule(context(), afterRoll, 'r', { roll: rollData })).results).toEqual({ gap: 3 });
    expect(failed(await runRule(context(), afterRoll, 'r', { roll: { ...rollData, hope: '3' } }))).toMatchObject({ code: 'value', path: '/rules/0/trigger' });
    expect(failed(await runRule(context(), afterRoll, 'r'))).toMatchObject({ code: 'value' });
    const marked = source({ rules: [{ id: 'm', trigger: { type: 'event', event: 'hp.marked' },
      steps: [{ type: 'let', value: expr('event.marked.count'), as: 'n' }] }] });
    // hp.marked also tells damage application from other saved changes and reports their Stress.
    expect(completed(await runRule(context(), marked, 'm', { marked: { count: 2, damage: true, stress: 0 } })).results).toEqual({ n: 2 });
    expect(failed(await runRule(context(), marked, 'm', { marked: { count: 2, damage: true, stress: 0, extra: 1 } }))).toMatchObject({ code: 'value' });
    expect(failed(await runRule(context(), marked, 'm', { marked: {} }))).toMatchObject({ code: 'value' });
    const act = source({ rules: [action([])] });
    expect(failed(await runRule(context(), act, 'act', { x: 1 }))).toMatchObject({ code: 'value' });
  });

  it('defaults producer-supplied roll identity fields and rejects inconsistent identities', async () => {
    const fields = ['weaponName', 'weaponRange', 'ownWeapon', 'damageSource', 'spellCard', 'spellDomain'];
    const rules = (phase: 'before' | 'after'): Rule[] => [{ id: 'r', label: 'Identity',
      trigger: { type: 'roll', phase, on: 'any', activation: 'optional' },
      steps: [{ type: 'let', value: Object.fromEntries(fields.map(field => [field, expr(`event.roll.${field}`)])), as: 'id' }] }];
    const before = source({ rules: rules('before') });
    const after = source({ rules: rules('after') });
    const context0 = { kind: rollData.kind, tags: rollData.tags, weapon: rollData.weapon, magic: rollData.magic };
    const defaults = { id: { weaponName: '', weaponRange: '', ownWeapon: false, damageSource: '', spellCard: '', spellDomain: '' } };
    expect(completed(await runRule(context(), before, 'r', { roll: context0 })).results).toEqual(defaults);
    expect(completed(await runRule(context(), after, 'r', { roll: rollData })).results).toEqual(defaults);
    const supplied = { weaponName: 'Gunblade', weaponRange: 'Melee', ownWeapon: true, damageSource: 'Siphon Essence',
      spellCard: 'conjure-swarm', spellDomain: 'Sage' };
    const expected = { id: supplied };
    expect(completed(await runRule(context(), before, 'r', { roll: { ...context0, weapon: true, ...supplied } })).results)
      .toEqual(expected);
    expect(completed(await runRule(context(), after, 'r', { roll: { ...rollData, weapon: true, ...supplied } })).results)
      .toEqual(expected);
    for (const [bad, message] of [
      [{ weaponName: 1 }, 'weaponName must be a string'],
      [{ ownWeapon: 'yes' }, 'ownWeapon must be a boolean'],
      [{ weaponName: 'Sword' }, 'a roll without a weapon'],
      [{ weaponRange: 'Melee' }, 'a roll without a weapon'],
      [{ ownWeapon: true }, 'a roll without a weapon'],
      [{ spellCard: 'conjure-swarm' }, 'spellCard and spellDomain'],
      [{ spellDomain: 'Sage' }, 'spellCard and spellDomain'],
    ] as Array<[Record<string, unknown>, string]>) for (const [rule, roll] of [[before, context0], [after, rollData]] as const) {
      const result = failed(await runRule(context(), rule, 'r', { roll: { ...roll, ...bad } }));
      expect(result).toMatchObject({ code: 'value', path: '/rules/0/trigger' });
      expect(result.message).toContain(message);
    }
  });

  it('matches roll triggers by target, audience and weapon scope', () => {
    const trigger = (extra: Partial<Extract<Trigger, { type: 'roll' }>>): Trigger =>
      ({ type: 'roll', phase: 'before', on: 'any', activation: 'optional', ...extra });
    const roll = { kind: 'action', tags: ['trait:Agility', 'attack'], weapon: true, magic: false };
    const self = { actor: 'hero', weapon: { slot: 'primary' as const, source: 'w1' } };
    expect(rollMatches(trigger({ on: 'duality' }), roll, self, 'hero', 'w1')).toBe(true);
    expect(rollMatches(trigger({ on: 'damage' }), roll, self, 'hero', 'w1')).toBe(false);
    expect(rollMatches(trigger({ on: 'trait:Agility' }), roll, self, 'hero', 'w1')).toBe(true);
    for (const tag of ['card:Ward', 'featureAction:card:Ward:cast', 'feat:Ward']) {
      expect(rollMatches(trigger({ on: `source:${tag}` }), { ...roll, tags: [...roll.tags, tag] }, self, 'hero', 'w1')).toBe(true);
      expect(rollMatches(trigger({ on: `source:${tag}` }), roll, self, 'hero', 'w1')).toBe(false);
    }
    expect(rollMatches(trigger({ on: 'source:legacy' }), { ...roll, tags: ['source:legacy'] }, self, 'hero', 'w1')).toBe(true);
    expect(rollMatches(trigger({ on: 'attack', scope: 'sourceWeapon' }), roll, self, 'hero', 'w1')).toBe(true);
    expect(rollMatches(trigger({ on: 'attack', scope: 'sourceWeapon' }), roll, self, 'hero', 'w2')).toBe(false);
    expect(rollMatches(trigger({ scope: 'secondaryWeapon' }), roll, self, 'hero', 'w1')).toBe(false);
    expect(rollMatches(trigger({}), roll, { actor: 'ally' }, 'hero', 'w1')).toBe(false);
    expect(rollMatches(trigger({ audience: 'ally' }), roll, { actor: 'ally' }, 'hero', 'w1')).toBe(true);
    expect(rollMatches(trigger({ audience: 'ally' }), roll, self, 'hero', 'w1')).toBe(false);
  });

  it('matches roll triggers by any one of their weapon classifiers, which never imply each other', () => {
    const trigger: Trigger = { type: 'roll', phase: 'before', on: 'damage', activation: 'optional', weaponClassifiers: ['arrows'] };
    const roll = { kind: 'damage', tags: ['damage'], weapon: true, magic: false };
    const meta = (classifiers?: string[]) => ({ actor: 'hero', weapon: { slot: 'primary' as const, ...classifiers && { classifiers } } });
    expect(rollMatches(trigger, roll, meta(['arrows', 'ammunition']), 'hero', 'q')).toBe(true);
    expect(rollMatches(trigger, roll, meta(['ammunition', 'firearm']), 'hero', 'q')).toBe(false);
    expect(rollMatches(trigger, roll, meta(), 'hero', 'q')).toBe(false);
    expect(rollMatches(trigger, roll, { actor: 'hero' }, 'hero', 'q')).toBe(false);
    expect(rollMatches({ ...trigger, weaponClassifiers: ['arrows', 'firearm'] }, roll, meta(['firearm']), 'hero', 'q')).toBe(true);
  });

  it('lists available actions, collects passive operations and detects watch edges', async () => {
    const src = source({ rules: [
      passive([{ type: 'modify', stat: 'evasion', value: expr('actor.tier') }]),
      action([], { condition: expr('gm.fear > 0') }),
      action([], { id: 'never', condition: false }),
      { id: 'low', trigger: { type: 'watch', condition: expr('actor.tracks.hp.available <= 2'), edge: 'enter' }, steps: [] },
    ] });
    expect(availableActions(context(), src).rules.map(rule => rule.id)).toEqual(['act']);
    expect(await collectPassive(context(), [src])).toEqual({ operations: [{ type: 'modify', source: 'src-1', stat: 'evasion', value: 2 }], diagnostics: [] });
    const hurt = context();
    hurt.state.actors.hero.tracks.hp.marked = 4;
    expect(watchTransitions(context(), hurt, src).rules.map(rule => rule.id)).toEqual(['low']);
    expect(watchTransitions(hurt, context(), src).rules).toEqual([]);
    const broken = source({ rules: [action([], { condition: expr('results.none') })] }, { raw: true });
    expect(availableActions(context(), broken).diagnostics).toMatchObject([{ code: 'reference', path: '/rules/0/condition' }]);
  });
  it('collects passive stat operations synchronously, only for the requested stats', () => {
    const templates: Template[] = [{ id: 'bonus', parameters: { amount: 'number' },
      steps: [{ type: 'modify', stat: 'evasion', value: expr('params.amount') }] }];
    const src = source({ rules: [
      passive([{ type: 'resource', id: 'pool', label: 'Pool', initial: 1 },
        { type: 'modify', stat: 'armorScore', value: expr('1 / actor.tracks.stress.marked') },
        { type: 'call', template: 'bonus', args: { amount: expr('actor.tier') } }]),
      { id: 'gated', trigger: { type: 'passive' }, condition: expr('actor.tracks.hope.current > 5'),
        steps: [{ type: 'modify', stat: 'evasion', value: 100 }] },
      passive([{ type: 'grant', stat: 'evasion', amount: 1, lifetime: 'source' },
        { type: 'damageRules', extraDice: expr('1 / actor.tracks.stress.marked') }], 'grants'),
      passive([{ type: 'modify', stat: 'proficiency', value: expr('2 / actor.tracks.stress.marked') }], 'unrelated'),
    ] }, { templates });
    const ctx = context({ templates });
    expect(collectPassiveStats(ctx, [src], ['evasion'])).toEqual({ diagnostics: [], operations: [
      { type: 'modify', source: 'src-1', stat: 'evasion', value: 2 },
      { type: 'grant', source: 'src-1', stat: 'evasion', lifetime: 'source', amount: 1 }] });
    expect(collectPassiveStats(ctx, [src], ['armorScore', 'proficiency'])).toMatchObject({ operations: [], diagnostics: [
      { path: '/rules/0/steps/1/value', source: 'src-1' }, { path: '/rules/3/steps/0/value', source: 'src-1' }] });
  });
});
