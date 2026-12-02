// Test support (automation v2 task R3). Since R3 the maintained catalogs hold every converting entry as a v2 `rules`
// block; the v1 originals live in the rewrite script's archive. Tests of the v1 engine, and v1/v2 parity tests, read the
// pre-R3 v1 catalogs through `v1CatalogText`/`v1Catalog`; tests of live play read the files as they are.

import { readFileSync } from 'node:fs';
import { basename } from 'node:path';
import { CATALOG_DIRECTORY, readArchive, restoreV1Catalog, type Archive } from './automation-v2/rewrite-catalogs';

let archive: Archive | undefined;
const cache = new Map<string, string>();

const fileName = (name: string): string => {
  const base = basename(name.replace(/\\/g, '/'));
  return base.endsWith('.json') ? base : `${base}.json`;
};

/** The maintained catalog file as it is served (v2 where R3 rewrote it). */
export function liveCatalogText(name: string): string {
  return readFileSync(`${CATALOG_DIRECTORY}${fileName(name)}`, 'utf8');
}

/** The maintained catalog with every rewritten source restored to its archived v1 original, as JSON text. */
export function v1CatalogText(name: string): string {
  const file = fileName(name);
  let text = cache.get(file);
  if (text === undefined) {
    archive ??= readArchive();
    text = JSON.stringify(restoreV1Catalog(JSON.parse(liveCatalogText(file)) as { entries?: unknown[] }, archive[file]), null, 1);
    cache.set(file, text);
  }
  return text;
}

/** Parsed `v1CatalogText`; a fresh copy on every call. */
export function v1Catalog<T = { entries: Array<Record<string, any>> } & Record<string, unknown>>(name: string): T {
  return JSON.parse(v1CatalogText(name)) as T;
}
