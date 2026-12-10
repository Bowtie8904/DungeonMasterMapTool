import { describe, expect, it, vi } from 'vitest';
import type { SourceState } from '../../automation/state';
import type { Operation, RuntimeResult, RuntimeSource, WorkflowState } from '../../automation/runtime';
import { buildBatch, buildRequestBatch, commitBatch, hostCommit, type AutomationBatch } from './batch';
import type { CommitRequest, CommitRun } from './surfaces';
import { sharedText } from '../text-catalog';

const NOTHING = sharedText('commit.nothingApplied');
const failed = (problem: string) => sharedText('commit.failed', { problem, nothing: NOTHING });
const unknown = (problem: string, label: string) => sharedText('commit.unknown', { problem, label });
const UNKNOWN_START = sharedText('commit.unknown', { problem: '', label: '' }).slice(0, 10);

const source: RuntimeSource = {
  key: 'feature-123', kind: 'feature', id: 'rally', name: 'Rally', category: 'classes',
  automation: { rules: [] },
};

const before: WorkflowState = {
  actors: {}, fear: { value: 0, max: 12 }, sources: {},
  quantities: {},
};

function completed(operations: Extract<RuntimeResult, { status: 'completed' }>['operations']): Extract<RuntimeResult, { status: 'completed' }> {
  const state: WorkflowState = {
    ...structuredClone(before),
    fear: { value: 1, max: 12 },
    sources: {
      [source.key]: {
        source: { kind: 'feature', name: 'Rally' },
        counters: { rally: { used: 1, per: 'rest' } },
      } as SourceState,
    },
  };
  return { status: 'completed', state, operations, reports: [], results: {} };
}

describe('automation batch contract', () => {
  it('maps workflow actors, snapshots touched sources and carries staged counter reset periods', () => {
    const result = completed([
      { type: 'use', source: source.key, counter: 'rally', used: 1, max: 1 },
      { type: 'change', resource: { resource: { actor: 'self', track: 'hope' } }, operation: 'gain',
        requested: 1, amount: 1, before: 2, after: 3 },
      { type: 'applyEffect', holder: 'self', id: 'effect-1', source: source.key,
        effect: { key: 'ward', name: 'Ward', kind: 'buff', duration: 'rest', stacking: 'stack' },
        params: { target: { actor: 'self' } } },
    ]);
    const batch = buildBatch(before, result, {
      actor: 'self', actors: { self: 'campaign-actor' }, source, rule: 'rally',
    });
    expect(batch).toMatchObject({
      version: 1,
      actorId: 'campaign-actor',
      source: { key: source.key, name: 'Rally' },
      rule: 'rally',
      sources: { [source.key]: { expected: null, kind: 'feature', name: 'Rally' } },
      operations: [
        { type: 'use', per: 'rest' },
        { type: 'change', resource: { resource: { actor: 'campaign-actor', track: 'hope' } } },
        { type: 'applyEffect', holder: 'campaign-actor', params: { target: { actor: 'campaign-actor' } } },
      ],
    });
  });

  it('requires mappings and staged counter metadata instead of guessing', () => {
    const result = completed([{ type: 'use', source: source.key, counter: 'rally', used: 1, max: 1 }]);
    expect(() => buildBatch(before, result, { actor: 'self', actors: {}, source, rule: 'rally' }))
      .toThrow('Workflow actor "self" has no Online Play character mapping.');
    const incomplete = completed([{ type: 'use', source: source.key, counter: 'missing', used: 1, max: 1 }]);
    expect(() => buildBatch(before, incomplete, { actor: 'self', actors: { self: 'a1' }, source, rule: 'rally' }))
      .toThrow('no reset period');
  });

  it('makes one request for a nonempty workflow and skips empty results', async () => {
    const transport = vi.fn(async () => new Response(JSON.stringify({ ok: true }), { status: 200 }));
    const batch = buildBatch(before, completed([{ type: 'report', source: source.key, text: 'Ready' }]), {
      actor: 'self', actors: { self: 'a1' }, source, rule: 'rally',
    });
    await expect(commitBatch(batch, transport)).resolves.toEqual({ ok: true });
    expect(transport).toHaveBeenCalledTimes(1);
    expect(transport).toHaveBeenCalledWith('/api/automation/batch', expect.objectContaining({ method: 'POST' }));
    const empty = buildBatch(before, completed([]), {
      actor: 'self', actors: { self: 'a1' }, source, rule: 'rally',
    });
    await expect(commitBatch(empty, transport)).resolves.toBeUndefined();
    expect(transport).toHaveBeenCalledTimes(1);
  });

  it('surfaces stale-state conflicts', async () => {
    const batch = buildBatch(before, completed([{ type: 'report', source: source.key, text: 'Ready' }]), {
      actor: 'self', actors: { self: 'a1' }, source, rule: 'rally',
    });
    await expect(commitBatch(batch, async () => new Response(JSON.stringify({
      error: 'The source changed.', sheet: { name: 'Hero' }, version: 'v2',
    }), { status: 409 }))).rejects.toMatchObject({
      status: 409, message: 'The source changed.', version: 'v2', latestSheet: { name: 'Hero' },
    });
  });
});

describe('one atomic batch per commit request', () => {
  const ward: RuntimeSource = { key: 'feature-456', kind: 'feature', id: 'ward', name: 'Ward', category: 'classes', automation: { rules: [] } };
  const hope = (from: number, to: number) => ({ type: 'spend', resource: { resource: { actor: 'self', track: 'hope' } },
    amount: from - to, before: from, after: to });
  const state = (hopeValue: number, sources: WorkflowState['sources'] = {}): WorkflowState => ({ ...structuredClone(before), sources,
    actors: { self: { tracks: { hope: { current: hopeValue, max: 6 } } } as never } });
  const run = (src: RuntimeSource, rule: string, from: WorkflowState, to: WorkflowState, operations: Operation[]): CommitRun => ({
    source: src, rule, label: src.name, before: from, folded: [], report: { title: src.name, lines: [] },
    result: { status: 'completed', state: to, operations, reports: [], results: {} },
  });
  const chained = () => {
    const s0 = state(5);
    const s1 = state(4, { [source.key]: { source: { kind: 'feature', name: 'Rally' }, resources: { charge: 1 } } as SourceState });
    const s2 = { ...structuredClone(s1), actors: state(3).actors };
    const request: CommitRequest = { actor: 'self', sources: [source, ward], label: 'Rally, Ward', runs: [
      run(source, 'option-rally', s0, s1, [hope(5, 4), { type: 'change', resource: { resource: { actor: 'self', source: source.key, resource: 'charge' } },
        operation: 'set', requested: 1, amount: 1, before: 0, after: 1 }]),
      run(ward, 'option-ward', s1, s2, [hope(4, 3), { type: 'applyEffect', holder: 'self', id: 'e-1', source: ward.key,
        effect: { key: 'warded', name: 'Warded', kind: 'buff', duration: 'scene', stacking: 'replaceKey' }, params: {} }]),
    ] };
    return request;
  };

  it('merges chained runs of several sources in run order, expecting every source as it was before the first run', () => {
    const batch = buildRequestBatch({ ...chained(), reports: [{ title: 'Rally', lines: ['x'.repeat(1200)] }] }, { self: 'hero' });
    expect(batch).toMatchObject({ actorId: 'hero', source: { key: source.key, name: 'Rally' }, rule: 'option-rally', label: 'Rally, Ward',
      sources: { [source.key]: { expected: null, kind: 'feature', name: 'Rally' }, [ward.key]: { expected: null, kind: 'feature', name: 'Ward' } } });
    expect(batch.operations.map(op => [op.type, op.before ?? null])).toEqual([['spend', 5], ['change', 0], ['spend', 4], ['applyEffect', null]]);
    expect(batch.reports).toEqual([{ title: 'Rally', lines: ['x'.repeat(1000)] }]);
    expect(buildRequestBatch(chained(), { self: 'hero' }).reports).toBeUndefined();
  });

  it('posts no report without its rule\'s report title: an untitled report is refused, never titled by the rule label', () => {
    expect(() => buildRequestBatch({ ...chained(), reports: [{ title: ' ', lines: ['spent 1 Hope'] }] }, { self: 'hero' }))
      .toThrow('An action report needs its rule\'s report title (texts.reportTitle); this one has none.');
  });

  it('names each run and the one roll in chat they change, and refuses runs changing different rolls', () => {
    const request = chained();
    const roll = { id: 7, ts: 70, rolls: [8, 4], total: 14, dice: [0, 1] };
    request.runs[0].roll = roll;
    request.runs[1].roll = roll;
    request.runs[1].result.operations.push({ type: 'rollModifier', source: ward.key, value: 1 });
    const batch = buildRequestBatch(request, { self: 'hero' });
    expect(batch.roll).toEqual({ id: 7, ts: 70, rolls: [8, 4], total: 14 });
    expect(batch.runs).toEqual([{ source: source.key, rule: 'option-rally', operations: 2, label: 'Rally' },
      { source: ward.key, rule: 'option-ward', operations: 3, label: 'Ward' }]);
    request.runs[1].roll = { ...roll, id: 8 };
    expect(() => buildRequestBatch(request, { self: 'hero' })).toThrow('only one roll in chat');
  });

  it('sends the options used on the roll in chat with it, and none without a roll', () => {
    const used = [{ name: 'Rally', costs: [{ kind: 'hope' as const, amount: 1 }] }];
    const request = { ...chained(), usedOptions: used };
    expect(buildRequestBatch(request, { self: 'hero' }).usedOptions).toBeUndefined();
    request.runs[0].roll = { id: 7, ts: 70, rolls: [8, 4], total: 14, dice: [0, 1] };
    expect(buildRequestBatch(request, { self: 'hero' }).usedOptions).toEqual(used);
  });

  it('refuses runs that do not chain, instead of sending a batch the host would apply against the wrong state', () => {
    const request = chained();
    request.runs[1].before = state(5);
    expect(() => buildRequestBatch(request, { self: 'hero' })).toThrow('does not continue from');
  });

  it('commits a request once and shows the committed sheet; a rejected or stale batch applies nothing and says so', async () => {
    const notify = vi.fn();
    const refresh = vi.fn(async () => {});
    const prepare = vi.fn(async () => {});
    const sheetState = { actorId: 'hero', version: 'v9', sheet: { name: 'Hero' } };
    let reply = new Response(JSON.stringify({ ok: true, sheetState }), { status: 200 });
    const transport = vi.fn(async () => reply);
    const commit = hostCommit({ actors: () => ({ self: 'hero' }), prepare, refresh, notify, transport });
    await expect(commit(chained())).resolves.toBe(true);
    expect(transport).toHaveBeenCalledOnce();
    expect(JSON.parse(String((transport.mock.calls[0] as unknown as [string, RequestInit])[1].body)).operations).toHaveLength(4);
    expect(prepare).toHaveBeenCalledOnce();
    expect(refresh).toHaveBeenCalledWith(sheetState);
    expect(notify).not.toHaveBeenCalled();

    const changed = 'The resource changed while this workflow was running. Reopen the action and try again.';
    reply = new Response(JSON.stringify({ error: changed,
      sheet: { name: 'Hero' }, version: 'v10' }), { status: 409 });
    await expect(commit(chained())).resolves.toBe(false);
    expect(refresh).toHaveBeenLastCalledWith();
    expect(notify).toHaveBeenLastCalledWith(failed(changed), 'Rally, Ward');

    reply = new Response(JSON.stringify({ error: 'Automation operation "modify" is not supported by this host.' }), { status: 400 });
    await expect(commit(chained())).resolves.toBe(false);
    expect(notify).toHaveBeenLastCalledWith(expect.stringContaining(NOTHING), 'Rally, Ward');

    // A lost answer is an unknown outcome: the sheet is reloaded and the player is never told that nothing was applied.
    refresh.mockClear();
    transport.mockRejectedValueOnce(new TypeError('Failed to fetch'));
    await expect(commit(chained())).resolves.toBe(false);
    expect(refresh).toHaveBeenCalledWith();
    expect(notify).toHaveBeenLastCalledWith(sharedText('commit.unknownCheck', { unknown: unknown('Failed to fetch', 'Rally, Ward') }), 'Rally, Ward');
    reply = new Response('not json', { status: 200 });
    await expect(commit(chained())).resolves.toBe(false);
    expect(notify.mock.lastCall![0]).toContain(UNKNOWN_START);

    const unmapped = hostCommit({ actors: () => ({}), notify, transport });
    const calls = transport.mock.calls.length;
    await expect(unmapped(chained())).resolves.toBe(false);
    expect(transport.mock.calls.length).toBe(calls);
  });

  it('treats gateway errors and answers that are not the host\'s JSON error as unknown outcomes', async () => {
    const cases: Array<[() => Response, boolean]> = [
      [() => new Response(JSON.stringify({ error: 'Bad gateway' }), { status: 502 }), true],
      [() => new Response('<html>Service Unavailable</html>', { status: 503 }), true],
      [() => new Response('', { status: 504 }), true],
      [() => new Response('<html>Bad request</html>', { status: 400 }), true],
      [() => new Response(JSON.stringify({ error: 'Unsupported automation batch version.' }), { status: 400 }), false],
    ];
    for (const [reply, unknown] of cases) {
      const notify = vi.fn();
      const refresh = vi.fn(async () => {});
      const commit = hostCommit({ actors: () => ({ self: 'hero' }), notify, refresh, transport: async () => reply() });
      await expect(commit(chained())).resolves.toBe(false);
      expect(notify.mock.calls[0][0]).toContain(unknown ? UNKNOWN_START : NOTHING);
      if (unknown) expect(refresh).toHaveBeenCalledWith();
    }
  });

  it('resends the very same request after a lost answer, so a host that already applied it applies it only once', async () => {
    const applied = new Set<string>();
    let hope = 5;
    let lose = true;
    // A host that applies each request ID once, and whose first answer is lost on the way back.
    const transport = vi.fn(async (_url: string, init?: RequestInit) => {
      const batch = JSON.parse(String(init!.body)) as AutomationBatch;
      if (!applied.has(batch.requestId!)) { applied.add(batch.requestId!); hope -= 2; }
      if (lose) { lose = false; throw new TypeError('Failed to fetch'); }
      return new Response(JSON.stringify({ ok: true }), { status: 200 });
    });
    const confirm = vi.fn(async () => true);
    const notify = vi.fn();
    await expect(hostCommit({ actors: () => ({ self: 'hero' }), notify, confirm, transport })(chained())).resolves.toBe(true);
    expect(confirm).toHaveBeenCalledWith(sharedText('commit.unknownRetry', { unknown: unknown('Failed to fetch', 'Rally, Ward') }), 'Rally, Ward');
    const ids = transport.mock.calls.map(call => (JSON.parse(String(call[1]!.body)) as AutomationBatch).requestId);
    expect(ids).toHaveLength(2);
    expect(ids[0]).toMatch(/^[A-Za-z0-9_-]{8,128}$/);
    expect(ids[1]).toBe(ids[0]);
    expect(hope).toBe(3);
    expect(notify).not.toHaveBeenCalled();
    // Each new request gets its own ID.
    expect(buildRequestBatch(chained(), { self: 'hero' }).requestId).not.toBe(buildRequestBatch(chained(), { self: 'hero' }).requestId);
  });

  it('says the roll was sent when the cost batch of a roll already in chat is rejected or its answer lost', async () => {
    const notify = vi.fn();
    const refresh = vi.fn(async () => {});
    let reply = () => new Response(JSON.stringify({ error: 'The resource changed while this workflow was running. Reopen the action and try again.' }), { status: 409 });
    const transport = vi.fn(async () => reply());
    const commit = hostCommit({ actors: () => ({ self: 'hero' }), notify, refresh, transport });
    await expect(commit({ ...chained(), rollSent: true })).resolves.toBe(false);
    // The committed sheet is reloaded; nothing is retried automatically.
    expect(refresh).toHaveBeenLastCalledWith();
    expect(transport).toHaveBeenCalledOnce();
    expect(notify).toHaveBeenLastCalledWith(sharedText('v2sheet.costsNotApplied', { problem: 'The resource changed while this workflow was running. Reopen the action and try again.' }), 'Rally, Ward');
    reply = () => { throw new TypeError('Failed to fetch'); };
    await expect(commit({ ...chained(), rollSent: true })).resolves.toBe(false);
    expect(notify.mock.lastCall![0]).toBe(sharedText('commit.unknownCheck', { unknown: sharedText('commit.unknownRollSent', { problem: 'Failed to fetch', label: 'Rally, Ward' }) }));
    // `rollSent` stays on the client: the wire batch is unchanged.
    expect(Object.keys(buildRequestBatch({ ...chained(), rollSent: true }, { self: 'hero' }))).not.toContain('rollSent');
  });
});
