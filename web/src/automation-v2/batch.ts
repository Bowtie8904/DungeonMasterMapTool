import { randomId } from '../random-id';
import { acceptSheetVersion, ApiError, hostFetch } from '../api';
import type { SourceKind, SourceState } from '../daggerheart/automation-state';
import type { RollSource } from '../protocol';
import type { JsonValue } from './evaluate';
import type { Operation, RuntimeResult, RuntimeSource, WorkflowState } from './runtime';
import { isPostedRollChange, type PostedRollRef, type V2Commit, type V2CommitRequest } from './surfaces';

export interface AutomationBatch {
  version: 1;
  actorId: string;
  source: { key: string; name: string };
  rule: string;
  label?: string;
  sources: Record<string, { expected: SourceState | null; kind: SourceKind; name: string }>;
  operations: ({ [key: string]: JsonValue })[];
  /**
   * The roll in chat of an after-roll run, with the faces and total the run read (stale check): the host records the rule's per-roll
   * claims on it (G2b) and applies the posted-roll operations to it.
   */
  roll?: { id: string | number; ts: number; rolls: number[]; total: number };
  /**
   * The action messages that record the batch: one "ACTION USED" message per report, the first carrying the batch's roll
   * operations. An empty list posts no message (unless the host adds death-move results). Absent: one message titled by
   * `label` with the batch's report and roll lines.
   */
  reports?: BatchReport[];
  /**
   * Client-generated ID of this request (8-128 of A-Z, a-z, 0-9, `_` and `-`). The host applies a request ID at most once per
   * session: a repeated ID returns success and applies and posts nothing, so a request whose answer was lost can be resent.
   */
  requestId?: string;
  /**
   * The rule runs of a multi-run request, in order: each run's source, rule, label and number of consecutive operations. The host
   * authorizes each run's posted-roll changes by that run's own source and rule. Absent: the batch is one run of `source`/`rule`.
   */
  runs?: { source: string; rule: string; operations: number; label?: string }[];
  /**
   * Task G3b2: the batch claims the benefit `benefit` (an option ID) of the chat report `message` for the acting character. Its
   * source and rule are that option's claim rule, of the inviting character's source; the host checks the claim and records it.
   */
  claim?: { message: { id: string | number; ts: number }; benefit: string };
}

export interface BatchReport { title: string; lines: string[]; rollSource?: RollSource;
  /** A chat follow-up rule (task G2e): the host resolves it against the batch's runs and attaches it as `actionFollowUp`. */
  followUp?: { rule: string; source: string };
  /**
   * The inviting rule of this report's run (task G3b2): the host attaches its claims as `actionBenefits`. Task K9: `maxClaims` is
   * the run's value of the rule's expression-valued `invite.maxClaims` (0 to 100).
   */
  invite?: { rule: string; source: string; maxClaims?: number } }

/** Limits of a batch report, matching the host. */
export const MAX_BATCH_REPORTS = 20;
export const MAX_REPORT_LINES = 100;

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
  /**
   * `unknownOutcome`: the answer did not come from the host's batch handler (a gateway error or a body that is not the host's
   * JSON error), so the batch may have been applied.
   */
  constructor(message: string, status: number, public readonly latestSheet?: Record<string, unknown>,
    public readonly version?: string, public readonly unknownOutcome = false) {
    super(message, status);
  }
}

/** Gateway statuses a proxy answers with even when the host may have applied the request. */
const GATEWAY_STATUSES = new Set([502, 503, 504]);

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
  // Task I5: a recorded permanent grant names the acting character holding its record effect.
  // Task Z5: a restored use names the character holding it.
  if ((mapped.type === 'applyEffect' || mapped.type === 'removeEffect' || mapped.type === 'grant' || mapped.type === 'restoreUse') && typeof mapped.holder === 'string'
      && !mapped.holder.startsWith('entity:')) {
    mapped.holder = actorId(mapped.holder, options);
  }
  if (mapped.type === 'applyEffect' && mapped.params)
    mapped.params = mapActorHandles(mapped.params, options);
  if ((mapped.type === 'editDice' || mapped.type === 'repostRoll') && mapped.from === 'event-roll') {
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
  // A repost (task H1) is made from the roll in chat too, so it names that roll like a change of it.
  const posted = result.operations.some(operation => isPostedRollChange(operation) || operation.type === 'repostRoll');
  if (posted && !options.roll) throw new Error('Changes to a roll in chat need the roll they change.');
  const operations = result.operations.map(operation => mapOperation(operation, options, result));
  const batch: AutomationBatch = {
    version: 1, actorId: actor, source: { key: options.source.key, name: options.source.name }, rule: options.rule,
    sources, operations,
  };
  if (options.label !== undefined) batch.label = options.label;
  // Every after-roll run names its roll, whose per-roll claims the host records (G2b).
  if (options.roll) batch.roll = { id: options.roll.id, ts: options.roll.ts, rolls: [...options.roll.rolls], total: options.roll.total };
  return batch;
}

/** A new request ID for a batch. */
const requestId = (): string => randomId();

const clip = (text: string, max: number) => text.length > max ? text.slice(0, max) : text;

/** Same value, regardless of object key order. */
function sameJson(a: unknown, b: unknown): boolean {
  if (a === b) return true;
  if (Array.isArray(a) || Array.isArray(b)) return Array.isArray(a) && Array.isArray(b) && a.length === b.length
    && a.every((item, i) => sameJson(item, b[i]));
  if (!isObject(a) || !isObject(b)) return false;
  const keys = Object.keys(a);
  return keys.length === Object.keys(b).length && keys.every(key => Object.hasOwn(b, key) && sameJson(a[key], b[key]));
}

/**
 * The request's reports as batch action messages. Task TX2c: a report is titled by its rule's `texts.reportTitle` (required on
 * every kind that posts one, `requiredRuleTexts`); a report without a title is an error, never titled by the bare rule label.
 */
function batchReports(reports: NonNullable<V2CommitRequest['reports']>): BatchReport[] {
  if (reports.length > MAX_BATCH_REPORTS) throw new Error(`A commit can post at most ${MAX_BATCH_REPORTS} action reports.`);
  return reports.map(report => {
    const lines = report.lines.length > MAX_REPORT_LINES ? [...report.lines.slice(0, MAX_REPORT_LINES - 1), '...'] : report.lines;
    const title = report.title.trim();
    if (!title) throw new Error('An action report needs its rule\'s report title (texts.reportTitle); this one has none.');
    return { title: clip(title, 240), lines: lines.map(line => clip(line, 1000)),
      ...report.rollSource && { rollSource: report.rollSource }, ...report.followUp && { followUp: { rule: report.followUp.rule, source: report.followUp.source } },
      ...report.invite && { invite: { rule: report.invite.rule, source: report.invite.source,
        ...report.invite.maxClaims !== undefined && { maxClaims: report.invite.maxClaims } } } };
  });
}

/**
 * Builds one batch for every run of a commit request, so they commit all or nothing (for example the selected roll options of
 * one roll, or a workflow and the options of the roll it requested). The runs must chain: each starts from the previous run's
 * staged state. The first run's source and rule identify the workflow, every touched source is expected as it was before the
 * first run, and the operations keep run order. The request's reports become the batch's action messages.
 */
export function buildRequestBatch(request: V2CommitRequest, actors: Readonly<Record<string, string>>): AutomationBatch {
  const [first, ...rest] = request.runs;
  if (!first) throw new Error('A commit request needs at least one run.');
  let previous = first;
  for (const run of rest) {
    if (run.before !== previous.result.state && !sameJson(run.before, previous.result.state))
      throw new Error(`"${run.label}" does not continue from "${previous.label}", so they cannot be applied together.`);
    previous = run;
  }
  const sources = new Map<string, RuntimeSource>(request.sources.map(source => [source.key, source]));
  for (const run of request.runs) sources.set(run.source.key, run.source);
  const merged: Completed = { ...previous.result, operations: request.runs.flatMap(run => run.result.operations) };
  // Task TX2b: the request's label is its rule's (required); the host requires it too.
  const label = clip(request.label.trim(), 240);
  if (!label) throw new Error('A commit names its rule by its label; this one has none.');
  // All posted-roll changes of one interaction share the roll in chat and go in this one batch (the host checks the roll once).
  const rolls = request.runs.flatMap(run => run.roll ? [run.roll] : []);
  if (rolls.some(roll => roll.id !== rolls[0].id || roll.ts !== rolls[0].ts))
    throw new Error('One commit can change only one roll in chat.');
  const batch = buildBatch(first.before, merged, { actor: request.actor, actors, source: first.source, sources: [...sources.values()],
    rule: first.rule, label, ...rolls.length && { roll: rolls[0] } });
  if (request.runs.length > 1) {
    for (const run of rest) if (!/^[A-Za-z0-9_-]{1,128}$/.test(run.rule) || ['__proto__', 'prototype', 'constructor'].includes(run.rule))
      throw new Error('Automation rule ID must be a local ID.');
    // Every run's source is in the snapshot, also one whose operations name no source (task J0: a summon's pool change runs as the
    // source that counts the entities), so the host can check its pool and state writes as that source's.
    for (const run of rest) if (!Object.hasOwn(batch.sources, run.source.key)) {
      const expected = first.before.sources[run.source.key];
      batch.sources[run.source.key] = { expected: expected === undefined ? null : structuredClone(expected),
        kind: previous.result.state.sources[run.source.key]?.source.kind ?? run.source.kind, name: run.source.name };
    }
    batch.runs = request.runs.map(run => ({ source: run.source.key, rule: run.rule, operations: run.result.operations.length,
      ...run.label.trim() && { label: clip(run.label.trim(), 240) } }));
  }
  if (request.reports) batch.reports = batchReports(request.reports);
  if (request.claim) batch.claim = { message: { id: request.claim.message.id, ts: request.claim.message.ts }, benefit: request.claim.benefit };
  batch.requestId = requestId();
  return batch;
}

export interface HostCommitOptions {
  /** Maps workflow actor IDs (the acting character is "self") to Online Play character IDs. */
  actors: () => Readonly<Record<string, string>>;
  /** Saves pending sheet edits before the batch is sent, so the host checks it against the sheet the player sees. */
  prepare?: () => Promise<void>;
  /** Shows the committed sheet (the response's sheet state when present), or reloads it after a conflict or an unknown outcome. */
  refresh?: (state?: BatchCommitResponse['sheetState']) => Promise<void>;
  /** Tells the player what happened when the request did not apply (or may have). */
  notify: (message: string, title: string) => Promise<void> | void;
  /**
   * Asks whether to send the same batch again after the host's answer was lost. The host applies a request ID at most once,
   * so this is safe. Without it the outcome is reported as unknown.
   */
  confirm?: (message: string, title: string) => Promise<boolean>;
  transport?: Transport;
}

/**
 * The sheet's commit callback (`V2Commit`) backed by the host: each request becomes one atomic host batch, which also posts
 * the request's reports. Resolves false, after telling the player, when nothing was applied: an invalid request or a host
 * rejection (stale state included). When the host's answer is lost (a network error or an unreadable response), the batch
 * may have been applied: the sheet is reloaded and the player may resend the same batch, which the host de-duplicates by its
 * request ID; if they do not, this resolves false with a message that the outcome is unknown, never "nothing was applied".
 */
export function hostCommit(options: HostCommitOptions): V2Commit {
  return async request => {
    // A later part of an interaction whose earlier part already applied says so instead of claiming nothing was applied.
    const nothing = request.partial ? `Nothing more was applied, but ${request.partial}` : 'Nothing was applied.';
    // A roll already in chat stays there; the player learns its costs were not applied (and the sheet shows what was).
    const failed = (message: string) => request.rollSent && !request.partial
      ? `The roll was sent, but its automation costs could not be applied: ${message}` : `${message} ${nothing}`;
    let batch: AutomationBatch;
    try {
      batch = buildRequestBatch(request, options.actors());
      // Saving pending sheet edits is host-bound too; it runs here, inside the commit, never before a roll is sent.
      await options.prepare?.();
    } catch (error) {
      await options.notify(failed((error as Error).message), request.label);
      return false;
    }
    for (;;) {
      try {
        const response = await commitBatch(batch, options.transport);
        await options.refresh?.(response?.sheetState);
        return true;
      } catch (error) {
        const message = (error as Error).message;
        if (error instanceof ApiError && !(error instanceof AutomationBatchError && error.unknownOutcome)) {
          // The host answered: the batch was rejected as a whole.
          if (error.status === 409) {
            try { await options.refresh?.(); } catch { /* the conflict is reported below */ }
          }
          await options.notify(failed(message), request.label);
          return false;
        }
        try { await options.refresh?.(); } catch { /* the unknown outcome is reported below */ }
        const unknown = `${request.rollSent ? 'The roll was sent. ' : ''}The host did not answer (${message}), so it is not known whether ${request.label} was applied.`;
        if (await options.confirm?.(`${unknown} Sending it again is safe: the host applies it at most once.`, request.label)) continue;
        await options.notify(`${unknown} Check the sheet and the chat before using it again.`, request.label);
        return false;
      }
    }
  };
}

async function responseError(response: Response): Promise<AutomationBatchError> {
  let body: { error?: unknown; sheet?: unknown; version?: unknown } = {};
  let hostAnswer = false;
  try {
    body = await response.json() as typeof body;
    hostAnswer = isObject(body) && typeof body.error === 'string';
  } catch {
    // Not the host's JSON error: a proxy or gateway answered, so the outcome is unknown.
  }
  const message = hostAnswer ? String(body.error) : `Automation batch failed (${response.status}).`;
  const sheet = isObject(body.sheet) ? body.sheet : undefined;
  const version = typeof body.version === 'string' ? body.version : undefined;
  return new AutomationBatchError(message, response.status, sheet, version, !hostAnswer || GATEWAY_STATUSES.has(response.status));
}

/**
 * Sends at most one HTTP request. An empty workflow creates no action message, except an after-roll run, whose per-roll claim the
 * host must record (G2b).
 */
export async function commitBatch(batch: AutomationBatch, transport: Transport = hostFetch): Promise<BatchCommitResponse | undefined> {
  // A claim, and a report whose invitation the host attaches (task G3b2), go to the host even without operations.
  if (batch.operations.length === 0 && !batch.roll && !batch.claim && !batch.reports?.some(report => report.invite)) return undefined;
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
