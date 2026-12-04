// Test support (automation v2 task R3). The maintained catalog files are the source of truth (user decision 2026-12-04) and hold
// v2 `rules` blocks only; the v1 originals of the sources R3 converted live in the frozen v1 archive (automation-v2/v1-archive.ts).
// Tests of the v1 engine, and v1/v2 parity tests, read the pre-R3 v1 catalogs through `v1CatalogText`/`v1Catalog`; tests of live
// play read the files as they are.

import { basename } from 'node:path';
import { CATALOG_DIRECTORY, readCatalog } from './automation-v2/catalog-folders';
import { catalogFiles, readArchive, restoreV1Catalog, type Archive } from './automation-v2/v1-archive';

export { catalogFiles };

let archive: Archive | undefined;
const cache = new Map<string, string>();

const fileName = (name: string): string => {
  const base = basename(name.replace(/\\/g, '/'));
  return base.endsWith('.json') ? base : `${base}.json`;
};

/**
 * The maintained catalog as it is served: since task C1 the combined envelope of its category folder,
 * as one-space JSON text (`name`: `classes`, `classes.json` or a path ending in either).
 */
const live = new Map<string, string>();
export function liveCatalogText(name: string): string {
  const file = fileName(name);
  let text = live.get(file);
  if (text === undefined) {
    text = `${JSON.stringify(readCatalog(CATALOG_DIRECTORY, file.slice(0, -5)), null, 1)}
`;
    live.set(file, text);
  }
  return text;
}

/** Parsed `liveCatalogText`: the combined envelope of a maintained category; a fresh copy on every call. */
export function liveCatalog<T = any>(name: string): T {
  return JSON.parse(liveCatalogText(name)) as T;
}

/** The maintained catalog with every archived source restored to its v1 original, as JSON text. */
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
