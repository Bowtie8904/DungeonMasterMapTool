// Test support: the test-owned catalogs and texts in src/test/resources/test-catalogs, shared with the Java tests (TestCatalogs.java).
// The folder has the format of the production catalog folder (one folder per category, one file per entry, a texts.json at the root) but
// holds small, fictional entries named after the mechanism they exercise ("Test Linked Lantern", "Test Pool Card"). Tests use
// these instead of the production catalogs, so a fix in the production data never breaks a test. Add an entry here when a test
// needs a mechanism none of the entries shows; never copy a production entry.
//
// The API mirrors the deprecated production-data helpers of this folder: `testCatalogText` / `testCatalog` for a served category,
// `testCatalogFiles` for every entry file, `testEntry` for one entry, and `testRulesData` for the Character Mancer's data.

import { readdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { CATEGORIES, readCatalog } from '../automation/catalog-folders';
import type { Category } from '../automation/schema';
import type { CompendiumEntry, CompendiumFile } from '../daggerheart/compendium';
import type { RulesData } from '../daggerheart/rules';

/** The test catalog folder (with a trailing slash). */
export const TEST_CATALOG_ROOT = fileURLToPath(new URL('../../../src/test/resources/test-catalogs/', import.meta.url));
/** The test texts file, installed as the texts in use by the test setup. */
export const TEST_TEXTS_FILE = `${TEST_CATALOG_ROOT}texts.json`;

const category = (name: string): string => {
  const base = name.replace(/\\/g, '/').split('/').pop()!;
  return base.endsWith('.json') ? base.slice(0, -5) : base;
};

const served = new Map<string, string>();

/** A test category as the host serves it: the combined envelope as one-space JSON text (`classes`, `classes.json` or a path). */
export function testCatalogText(name: string): string {
  const key = category(name);
  let text = served.get(key);
  if (text === undefined) {
    text = `${JSON.stringify(readCatalog(TEST_CATALOG_ROOT, key), null, 1)}\n`;
    served.set(key, text);
  }
  return text;
}

/** Parsed `testCatalogText`; a fresh copy on every call. */
export function testCatalog<T = CompendiumFile>(name: string): T {
  return JSON.parse(testCatalogText(name)) as T;
}

/** A fresh copy of the entry `id` of a test category; throws naming the category when it has none. */
export function testEntry<T = CompendiumEntry>(name: string, id: string): T {
  const entry = testCatalog<{ entries: Array<{ id: string }> }>(name).entries.find(item => item.id === id);
  if (!entry) throw new Error(`The test catalog ${category(name)} has no entry "${id}" (src/test/resources/test-catalogs/${category(name)}/).`);
  return entry as T;
}

export interface TestCatalogFile { category: Category; stem: string; entry: Record<string, unknown> }

/** Every test entry file, in category and file order. */
export function testCatalogFiles(): TestCatalogFile[] {
  const files: TestCatalogFile[] = [];
  for (const name of CATEGORIES) {
    const folder = `${TEST_CATALOG_ROOT}${name}/`;
    let names: string[];
    try {
      names = readdirSync(folder);
    } catch {
      continue;
    }
    for (const file of names.filter(item => item.endsWith('.json') && item !== '_category.json').sort())
      files.push({ category: name, stem: file.slice(0, -5), entry: JSON.parse(readFileSync(folder + file, 'utf8')) as Record<string, unknown> });
  }
  return files;
}

/** The Character Mancer's rules data from the test catalogs (what `loadRulesData` fetches from the host). */
export function testRulesData(): RulesData {
  const entries = (name: string) => testCatalog(name).entries;
  return {
    classes: entries('classes'), ancestries: entries('ancestries'), communities: entries('communities'), weapons: entries('weapons'),
    armor: entries('armor'), consumables: entries('consumables'), items: entries('items'), cards: entries('domain-cards'),
    transformations: entries('transformations'),
  };
}
