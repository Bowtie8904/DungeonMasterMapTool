// @deprecated Production data: only for production-data-validity.test.ts. Tests use test-support/test-catalogs.ts (see docs/DEVELOPMENT.md, "Test data").
// Test support: the maintained catalogs (dmmap-daggerheart) as the host serves them. The catalog files are the source of truth.

import { basename } from 'node:path';
import { CATALOG_DIRECTORY, catalogSources, readCatalog } from '../automation/catalog-folders';

/** The logical file name (`classes.json`) of every maintained category. */
export function catalogFiles(): string[] {
  return catalogSources(CATALOG_DIRECTORY).map(source => `${source.category}.json`);
}

const fileName = (name: string): string => {
  const base = basename(name.replace(/\\/g, '/'));
  return base.endsWith('.json') ? base : `${base}.json`;
};

/**
 * The maintained catalog as it is served: the combined envelope of its category folder, as one-space JSON text (`name`:
 * `classes`, `classes.json` or a path ending in either).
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
