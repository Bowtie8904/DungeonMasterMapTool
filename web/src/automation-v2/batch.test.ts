import { describe, expect, it, vi } from 'vitest';
import type { SourceState } from '../daggerheart/automation-state';
import type { RuntimeResult, RuntimeSource, WorkflowState } from './runtime';
import { buildBatch, commitBatch } from './batch';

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

  it('surfaces stale-state conflicts and directs clients to update old hosts', async () => {
    const batch = buildBatch(before, completed([{ type: 'report', source: source.key, text: 'Ready' }]), {
      actor: 'self', actors: { self: 'a1' }, source, rule: 'rally',
    });
    await expect(commitBatch(batch, async () => new Response(JSON.stringify({
      error: 'The source changed.', sheet: { name: 'Hero' }, version: 'v2',
    }), { status: 409 }))).rejects.toMatchObject({
      status: 409, message: 'The source changed.', version: 'v2', latestSheet: { name: 'Hero' },
    });
    await expect(commitBatch(batch, async () => new Response('', { status: 404 })))
      .rejects.toThrow('Ask the DM to update the host.');
  });
});
