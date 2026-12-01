import { acceptSheetVersion, ApiError, hostFetch } from '../api';
import type { SourceKind, SourceState } from '../daggerheart/automation-state';
import type { JsonValue } from './evaluate';
import type { Operation, RuntimeResult, RuntimeSource, WorkflowState } from './runtime';
import { isPostedRollChange, type PostedRollRef } from './surfaces';

export interface AutomationBatch {
  version: 1;
  actorId: string;
  source: { key: string; name: string };
  rule: string;
  label?: string;
  sources: Record<string, { expected: SourceState | null; kind: SourceKind; name: string }>;
  operations: ({ [key: string]: JsonValue })[];
  /** The roll in chat that the posted-roll operations change, with the faces and total the run read (stale check). */
  roll?: { id: string | number; ts: number; rolls: number[]; total: number };
}

export interface BatchOptions {
  /** Workflow actor ID for the character that initiated the run. */
  actor: string;
  /** Maps workflow actor IDs (such as "self") to Online Play character IDs. */
  actors: Readonly<Record<string, string>>;
  source: RuntimeSource;
  sources?: readonly RuntimeSource[];
  rule: string;
  label?: string;
  /** The roll in chat of an after-roll run (`V2CommitRun.roll`); required when the result changes that roll. */
  roll?: PostedRollRef;
}

export interface BatchCommitResponse {
  ok: true;
  sheetState?: { actorId: string; version: string; sheet: Record<string, unknown> };
}

export class AutomationBatchError extends ApiError {
  constructor(message: string, status: number, public readonly latestSheet?: Record<string, unknown>,
    public readonly version?: string) {
    super(message, status);
  }
}

type Completed = Extract<RuntimeResult, { status: 'completed' }>;
type Transport = (url: string, options?: RequestInit) => Promise<Response>;

const isObject = (value: unknown): value is Record<string, unknown> =>
  value !== null && typeof value === 'object' && !Array.isArray(value);

function actorId(id: string, options: BatchOptions): string {
  const mapped = options.actors[id];
  if (!mapped) throw new Error(`Workflow actor "${id}" has no Online Play character mapping.`);
  return mapped;
}

function sourceMap(options: BatchOptions): Map<string, RuntimeSource> {
  const result = new Map((options.sources ?? [options.source]).map(source => [source.key, source]));
  result.set(options.source.key, options.source);
  return result;
}

function collectSources(operation: Operation, out: Set<string>): void {
  if (typeof operation.source === 'string') out.add(operation.source);
  const ref = operation.resource;
  if (isObject(ref) && isObject(ref.resource) && typeof ref.resource.source === 'string')
    out.add(ref.resource.source);
}

function mapActorHandles(value: JsonValue, options: BatchOptions): JsonValue {
  if (Array.isArray(value)) return value.map(item => mapActorHandles(item, options));
  if (!isObject(value)) return value;
  if (Object.keys(value).length === 1 && typeof value.actor === 'string')
    return { actor: actorId(value.actor, options) };
  return Object.fromEntries(Object.entries(value).map(([key, child]) =>
    [key, mapActorHandles(child as JsonValue, options)]));
}

function mapOperation(operation: Operation, options: BatchOptions, result: Completed): { [key: string]: JsonValue } {
  const mapped = structuredClone(operation) as { [key: string]: JsonValue };
  if (mapped.resource && isObject(mapped.resource) && isObject(mapped.resource.resource)) {
    const resource = mapped.resource.resource;
    if (typeof resource.actor === 'string') resource.actor = actorId(resource.actor, options);
  }
  if ((mapped.type === 'applyEffect' || mapped.type === 'removeEffect') && typeof mapped.holder === 'string'
      && !mapped.holder.startsWith('entity:')) {
    mapped.holder = actorId(mapped.holder, options);
  }
  if (mapped.type === 'applyEffect' && mapped.params)
    mapped.params = mapActorHandles(mapped.params, options);
  if (mapped.type === 'editDice' && mapped.from === 'event-roll') {
    // The run selected `event.roll.dice` entries; the host addresses the faces of the roll message.
    const positions = options.roll?.dice ?? [];
    mapped.dice = (Array.isArray(mapped.dice) ? mapped.dice : []).map(index => {
      const position = typeof index === 'number' ? positions[index] : undefined;
      if (position === undefined) throw new Error('An edited die of the roll in chat has no position among its faces.');
      return position;
    });
  }
  if (mapped.type === 'use') {
    const key = typeof mapped.source === 'string' ? mapped.source : '';
    const counter = typeof mapped.counter === 'string' ? mapped.counter : '';
    const per = result.state.sources[key]?.counters?.[counter]?.per;
    if (!per) throw new Error(`The staged result has no reset period for counter "${counter}" on "${key}".`);
    mapped.per = per;
  }
  return mapped;
}

/** Builds one closed host request from the runtime's completed staged result. */
export function buildBatch(before: WorkflowState, result: Completed, options: BatchOptions): AutomationBatch {
  if (result.status !== 'completed') throw new Error('Only completed automation workflows can be committed.');
  if (!/^[A-Za-z0-9_-]{1,128}$/.test(options.rule)
      || ['__proto__', 'prototype', 'constructor'].includes(options.rule))
    throw new Error('Automation rule ID must be a local ID.');
  const actor = actorId(options.actor, options);
  const availableSources = sourceMap(options);
  const touched = new Set<string>([options.source.key]);
  for (const operation of result.operations) collectSources(operation, touched);
  const sources: AutomationBatch['sources'] = {};
  for (const key of touched) {
    const source = availableSources.get(key);
    if (!source) throw new Error(`Automation source "${key}" has no source definition for the host batch.`);
    const expected = before.sources[key] ?? null;
    const staged = result.state.sources[key];
    sources[key] = { expected: expected === null ? null : structuredClone(expected),
      kind: staged?.source.kind ?? source.kind, name: staged?.source.name ?? source.name };
  }
  if (result.operations.some(operation => operation.type === 'dualityDice' && operation.operation === 'repeat'))
    throw new Error('A repeated roll is posted by the roll owner after the commit; remove it from the batch operations.');
  const posted = result.operations.some(isPostedRollChange);
  if (posted && !options.roll) throw new Error('Changes to a roll in chat need the roll they change.');
  const operations = result.operations.map(operation => mapOperation(operation, options, result));
  const batch: AutomationBatch = {
    version: 1, actorId: actor, source: { key: options.source.key, name: options.source.name }, rule: options.rule,
    sources, operations,
  };
  if (options.label !== undefined) batch.label = options.label;
  if (posted && options.roll) batch.roll = { id: options.roll.id, ts: options.roll.ts, rolls: [...options.roll.rolls], total: options.roll.total };
  return batch;
}

async function responseError(response: Response): Promise<AutomationBatchError> {
  let body: { error?: unknown; sheet?: unknown; version?: unknown } = {};
  try {
    body = await response.json() as typeof body;
  } catch {
    // Older hosts may return an empty response body.
  }
  const message = typeof body.error === 'string' ? body.error : `Automation batch failed (${response.status}).`;
  const sheet = isObject(body.sheet) ? body.sheet : undefined;
  const version = typeof body.version === 'string' ? body.version : undefined;
  return new AutomationBatchError(message, response.status, sheet, version);
}

/** Sends at most one HTTP request; empty workflows do not create an action message. */
export async function commitBatch(batch: AutomationBatch, transport: Transport = hostFetch): Promise<BatchCommitResponse | undefined> {
  if (batch.operations.length === 0) return undefined;
  const response = await transport('/api/automation/batch', {
    method: 'POST',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json', 'X-DMMT-Sheet-Response': '1' },
    body: JSON.stringify(batch),
  });
  if (response.status === 404 || response.status === 405)
    throw new AutomationBatchError('This host does not support automation batches. Ask the DM to update the host.', response.status);
  if (!response.ok) {
    const error = await responseError(response);
    if (error.status === 409 && error.version && error.latestSheet)
      acceptSheetVersion(batch.actorId, error.version, error.latestSheet);
    throw error;
  }
  const value: unknown = await response.json();
  if (!isObject(value) || value.ok !== true)
    throw new Error('The host returned an invalid automation batch response.');
  const rawState = value.sheetState;
  if (isObject(rawState) && typeof rawState.actorId === 'string' && typeof rawState.version === 'string'
      && isObject(rawState.sheet)) {
    acceptSheetVersion(rawState.actorId, rawState.version, rawState.sheet);
    return { ok: true, sheetState: rawState as BatchCommitResponse['sheetState'] };
  }
  return { ok: true };
}
