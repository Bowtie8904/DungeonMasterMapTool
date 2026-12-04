// Task CE4: the entry editor's calls to the host (CE3 endpoints, details in docs/DAGGERHEART_DATA.md "Saving entries in the app").
// `GET /api/dm/catalog/{category}/entries/{id}` loads one entry with its file's revision, `PUT` the same URL overwrites it (409 when
// the file changed since that revision, 400 with the validator's diagnostics), `POST /api/dm/catalog/{category}/entries` saves a
// separate entry under a new, unique name. The entry list reads the compendium index and categories.

import { isObject } from '../automation-v2/diagnostics';

export interface HttpResult { status: number; body: unknown }
/** One request to the host (the DM compendium adds its bearer token). */
export type EditorHttp = (method: 'GET' | 'PUT' | 'POST', url: string, body?: unknown) => Promise<HttpResult>;

export interface CategoryItem { category: string; label: string; count: number }
export interface EntryItem { id: string; name: string; raw: Record<string, unknown> }
export interface LoadedEntry { id: string; revision: string; entry: Record<string, unknown> }

export type SaveResult =
  | { status: 'saved'; id: string; revision: string }
  | { status: 'conflict'; message: string }
  | { status: 'invalid'; message: string; diagnostics: unknown[] }
  | { status: 'failed'; message: string };

const message = (body: unknown, fallback: string) => isObject(body) && typeof body.error === 'string' ? body.error : fallback;

function failure(result: HttpResult): Error {
  return new Error(message(result.body, `The host answered ${result.status}.`));
}

const entryUrl = (category: string, id?: string) =>
  `/api/dm/catalog/${encodeURIComponent(category)}/entries${id === undefined ? '' : `/${encodeURIComponent(id)}`}`;

export async function listCategories(http: EditorHttp): Promise<CategoryItem[]> {
  const result = await http('GET', '/api/compendium');
  if (result.status !== 200) throw failure(result);
  const body = result.body;
  const items: unknown[] = Array.isArray(body) ? body : isObject(body) && Array.isArray(body.categories) ? body.categories : [];
  return items.filter(isObject).filter(item => typeof item.category === 'string').map(item => ({
    category: item.category as string, label: typeof item.label === 'string' ? item.label : item.category as string,
    count: typeof item.count === 'number' ? item.count : 0,
  }));
}

export async function listEntries(http: EditorHttp, category: string): Promise<EntryItem[]> {
  const result = await http('GET', `/api/compendium/${encodeURIComponent(category)}`);
  if (result.status !== 200) throw failure(result);
  const entries = isObject(result.body) && Array.isArray(result.body.entries) ? result.body.entries : [];
  return entries.filter(isObject).filter(item => typeof item.id === 'string').map(item => ({
    id: item.id as string, name: typeof item.name === 'string' ? item.name : item.id as string, raw: item,
  }));
}

export async function loadEntry(http: EditorHttp, category: string, id: string): Promise<LoadedEntry> {
  const result = await http('GET', entryUrl(category, id));
  if (result.status !== 200 || !isObject(result.body) || !isObject(result.body.entry) || typeof result.body.revision !== 'string')
    throw failure(result);
  return { id, revision: result.body.revision, entry: result.body.entry };
}

function saveResult(result: HttpResult): SaveResult {
  const body = result.body;
  if (result.status === 200 && isObject(body) && typeof body.id === 'string' && typeof body.revision === 'string')
    return { status: 'saved', id: body.id, revision: body.revision };
  if (result.status === 409) return { status: 'conflict', message: message(body, '') };
  if (result.status === 400 && isObject(body) && Array.isArray(body.diagnostics))
    return { status: 'invalid', message: message(body, ''), diagnostics: body.diagnostics };
  return { status: 'failed', message: message(body, `The host answered ${result.status}.`) };
}

/** Save: overwrites the entry in place, from the revision it was loaded at. */
export async function saveEntry(http: EditorHttp, category: string, id: string, revision: string, entry: Record<string, unknown>): Promise<SaveResult> {
  try {
    return saveResult(await http('PUT', entryUrl(category, id), { revision, entry }));
  } catch (error) {
    return { status: 'failed', message: (error as Error).message };
  }
}

/** Save as new: a separate entry under a new name (409 when the name is taken in the category). */
export async function saveAsNew(http: EditorHttp, category: string, name: string, entry: Record<string, unknown>): Promise<SaveResult> {
  try {
    return saveResult(await http('POST', entryUrl(category), { name, entry }));
  } catch (error) {
    return { status: 'failed', message: (error as Error).message };
  }
}

/** The DM compendium's requests: same origin, its bearer token, JSON in and out. */
export function bearerHttp(token: string): EditorHttp {
  return async (method, url, body) => {
    const response = await fetch(url, {
      method, credentials: 'omit', cache: 'no-store',
      headers: { Authorization: `Bearer ${token}`, ...body !== undefined && { 'Content-Type': 'application/json' } },
      ...body !== undefined && { body: JSON.stringify(body) },
    });
    let parsed: unknown = null;
    try { parsed = await response.json(); } catch { parsed = null; }
    return { status: response.status, body: parsed };
  };
}
