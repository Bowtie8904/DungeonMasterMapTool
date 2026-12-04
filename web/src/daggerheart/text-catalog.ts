// The shared player-visible texts file `texts.json` at the root of the catalog folder (dmmap-daggerheart), read by the
// browser from `GET /api/texts` and by the host (TextCatalog.java). Format (docs/DAGGERHEART_DATA.md, "Shared texts"):
//   {"format": "dmmap-daggerheart-texts", "version": 1, "texts": {"<key>": "<template>", ...}}
// Keys are flat dotted names. A template key holds one template with `{placeholder}`s (`{{` and `}}` are literal braces, as in
// `formatText`); a plural key `k` is stored as `k.one` (for exactly 1) and `k.many`; a join key holds a separator used verbatim
// (may be empty, no placeholders). Every key the code knows (`TEXT_KEYS`) must be present, no other key may be, and each template
// may use only its key's placeholders. A missing or malformed file or key is an error, never replaced by wording in code.
import keyList from '../../../src/main/resources/daggerheart/texts-keys.json';
import { useTextSource } from '../automation/text-source';
import { formatText, templatePlaceholders, type TextVars } from '../core/util/text-template';

export const TEXTS_FORMAT = 'dmmap-daggerheart-texts';
export const TEXTS_VERSION = 1;
/** The browser route serving the catalog folder's `texts.json`. */
export const TEXTS_ROUTE = '/api/texts';

export type TextKind = 'template' | 'plural' | 'join';
export interface TextKeySpec { kind: TextKind; placeholders: readonly string[] }

/**
 * The keys the code reads, with their kind and allowed placeholders: the single key list
 * `src/main/resources/daggerheart/texts-keys.json`, which the host reads as `TextCatalog.KEYS`. TextCatalog.java checks each
 * entry's shape when it loads the list; text-catalog.test.ts checks it here.
 */
export const TEXT_KEYS: Readonly<Record<string, TextKeySpec>> = keyList.keys as Readonly<Record<string, TextKeySpec>>;

const KEY = /^[a-z][A-Za-z0-9]*(?:\.[a-z0-9][A-Za-z0-9]*)*$/;

/** The problems of a texts file against `keys`; empty when it is valid. Mirrors `TextCatalog.problems` (same order and wording). */
export function textsFileProblems(file: unknown, keys: Readonly<Record<string, TextKeySpec>> = TEXT_KEYS): string[] {
  if (!file || typeof file !== 'object' || Array.isArray(file)) return ['must be a JSON object'];
  const object = file as Record<string, unknown>;
  const problems: string[] = [];
  if (object.format !== TEXTS_FORMAT) problems.push(`format must be "${TEXTS_FORMAT}"`);
  if (object.version !== TEXTS_VERSION) problems.push(`version must be ${TEXTS_VERSION}`);
  const texts = object.texts;
  if (!texts || typeof texts !== 'object' || Array.isArray(texts)) {
    problems.push('texts must be an object of keys and texts');
    return problems;
  }
  const values = texts as Record<string, unknown>;
  const expected = new Map<string, string>();
  for (const key of Object.keys(keys).sort(byCodeUnit)) {
    if (!KEY.test(key)) problems.push(`key "${key}" is not a dotted name`);
    if (keys[key].kind === 'plural') { expected.set(`${key}.one`, key); expected.set(`${key}.many`, key); } else expected.set(key, key);
  }
  for (const stored of Object.keys(values).sort(byCodeUnit)) if (!expected.has(stored)) problems.push(`unknown text "${stored}"`);
  for (const [stored, key] of expected) {
    const spec = keys[key];
    const value = values[stored];
    if (value === undefined) { problems.push(`missing text "${stored}"`); continue; }
    if (typeof value !== 'string') { problems.push(`text "${stored}" must be a string`); continue; }
    if (spec.kind !== 'join' && !value.trim()) problems.push(`text "${stored}" must not be empty`);
    for (const name of templatePlaceholders(value))
      if (spec.kind === 'join' || !spec.placeholders.includes(name)) problems.push(`text "${stored}" uses unknown placeholder {${name}}`);
  }
  return problems;
}

function byCodeUnit(a: string, b: string): number {
  return a < b ? -1 : a > b ? 1 : 0;
}

/** A validated texts file. */
export class TextCatalog {
  private constructor(private readonly texts: Readonly<Record<string, string>>, private readonly keys: Readonly<Record<string, TextKeySpec>>) {}

  /** Validates a parsed texts file against `keys` (the code's `TEXT_KEYS`); throws an Error naming `where` and every problem. */
  static from(file: unknown, where = 'texts.json', keys: Readonly<Record<string, TextKeySpec>> = TEXT_KEYS): TextCatalog {
    const problems = textsFileProblems(file, keys);
    if (problems.length) throw new Error(`The shared texts file ${where} is invalid: ${problems.join('; ')}`);
    return new TextCatalog({ ...(file as { texts: Record<string, string> }).texts }, keys);
  }

  /** A template key's text with its placeholders filled. */
  text(key: string, vars: TextVars = {}): string {
    return formatText(this.stored(key, 'template', key), vars);
  }

  /** A plural key's text for `n` (`.one` for exactly 1, `.many` otherwise), with its placeholders filled. */
  plural(key: string, n: number, vars: TextVars = {}): string {
    return formatText(this.stored(key, 'plural', `${key}.${n === 1 ? 'one' : 'many'}`), vars);
  }

  /** A join key's separator. */
  join(key: string): string {
    return this.stored(key, 'join', key);
  }

  private stored(key: string, kind: TextKind, stored: string): string {
    if (this.keys[key]?.kind !== kind) throw new Error(`Unknown ${kind} text key "${key}"`);
    return this.texts[stored];
  }
}

/** The host refused the texts file; `status` is its HTTP status (401 before login). */
export class TextsLoadError extends Error {
  constructor(message: string, readonly status: number) {
    super(message);
  }
}

/**
 * Loads the catalog folder's texts from the host (`GET /api/texts`). Rejects with an Error naming the problem when the host has no
 * texts file, cannot serve it or serves an invalid one.
 */
export async function loadTextCatalog(fetcher: (path: string) => Promise<Response> = path => fetch(path, { credentials: 'same-origin' })): Promise<TextCatalog> {
  const response = await fetcher(TEXTS_ROUTE);
  if (!response.ok) {
    let reason = `HTTP ${response.status}`;
    try { reason = (await response.json() as { error?: string }).error ?? reason; } catch { /* not JSON */ }
    throw new TextsLoadError(`Could not load the shared texts file: ${reason}`, response.status);
  }
  let file: unknown;
  try { file = await response.json(); } catch { throw new Error('The shared texts file is not valid JSON'); }
  return TextCatalog.from(file);
}

// The texts in use. A page loads them once when it connects (`installHostTexts`, before it shows anything); tests and
// command-line tools install the shipped file (text-catalog-node.ts). Every shared phrase is read through these helpers; a lookup
// before the texts are loaded is an error, never a fallback to wording in code.
let active: TextCatalog | undefined;

/** Makes `catalog` the texts every shared phrase is read from, the automation engine's included. */
export function useTextCatalog(catalog: TextCatalog): void {
  active = catalog;
  useTextSource(catalog);
}

/** The texts in use; throws when none are loaded. */
export function textCatalog(): TextCatalog {
  if (!active) throw new Error('The shared texts file is not loaded');
  return active;
}

/** A template key's text from the texts in use. */
export function sharedText(key: string, vars: TextVars = {}): string {
  return textCatalog().text(key, vars);
}

/** A plural key's text for `n` from the texts in use. */
export function sharedPlural(key: string, n: number, vars: TextVars = {}): string {
  return textCatalog().plural(key, n, vars);
}

/** A join key's separator from the texts in use. */
export function sharedJoin(key: string): string {
  return textCatalog().join(key);
}

let loading: Promise<TextCatalog> | undefined;

/**
 * Loads the host's texts once per page (`GET /api/texts` through `fetcher`, normally `hostFetch`) and makes them the
 * texts in use. Called when a page connects, before it shows anything, so no roll ever waits for it.
 */
export function installHostTexts(fetcher: (path: string) => Promise<Response>): Promise<TextCatalog> {
  // Texts installed otherwise (tests, command-line tools) are the texts in use.
  if (active && !loading) return Promise.resolve(active);
  loading ??= loadTextCatalog(fetcher).then(catalog => { useTextCatalog(catalog); return catalog; },
    error => { loading = undefined; throw error; });
  return loading;
}

/**
 * `load` (normally `() => installHostTexts(fetcher)`), retried after a failure (a network blip, a host restart, a 500) with the
 * connection's backoff `delay` until it succeeds; `onRetry` hears each failure before the wait. A refusal before login (401) is not
 * retried: it rejects for the caller's login handling.
 */
export async function retryTexts(load: () => Promise<TextCatalog>, onRetry: (error: Error, attempt: number) => void,
  delay: (attempt: number) => number, wait: (ms: number) => Promise<void> = ms => new Promise(resolve => setTimeout(resolve, ms))): Promise<TextCatalog> {
  for (let attempt = 0; ; attempt++) {
    try {
      return await load();
    } catch (error) {
      if (error instanceof TextsLoadError && error.status === 401) throw error;
      onRetry(error as Error, attempt);
      await wait(delay(attempt));
    }
  }
}
