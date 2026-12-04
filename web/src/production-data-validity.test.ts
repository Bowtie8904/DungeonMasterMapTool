// The only test that reads the production data (dmmap-daggerheart/), and only to check that it is valid: every catalog file
// parses and is laid out as the host reads it, every entry passes the catalog and automation validators, every file is in the
// format the host writes, and texts.json holds exactly the keys of texts-keys.json with their allowed placeholders.
// It never checks what the entries or texts say, nor how many there are: the catalogs change with every fix, and the tests of
// the mechanisms use the test catalogs (test-support/test-catalogs.ts). The host side is ProductionDataValidityTest.java.
import { readdirSync, readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { loadCatalogSources } from './automation/catalog';
import { CATALOG_DIRECTORY, CATEGORIES, CATEGORY_FILE, catalogSources, readCatalog, readCategoryFolder } from './automation/catalog-folders';
import { isObject } from './core/util/json';
import { loadCompendiumFile } from './daggerheart/catalog-loader';
import { SHIPPED_TEXTS_FILE } from './daggerheart/text-catalog-node';
import { TextCatalog, textsFileProblems } from './daggerheart/text-catalog';
import { validateEntry } from './entry-editor/checks';
import { catalogFiles, CATALOG_ROOT } from './test-support/entry-catalog';
import { entryTextWith, fileText } from './test-support/entry-file-format';

/** The explicit automation sources of an entry (its own, its features' and spells', depth first), by JSON Pointer. */
function sourcesOf(source: unknown, path: string, out: Array<[string, unknown]> = []): Array<[string, unknown]> {
  if (!isObject(source)) return out;
  if (source.automation !== undefined) out.push([`${path}/automation`, source.automation]);
  for (const key of ['features', 'spells'] as const)
    if (Array.isArray(source[key])) (source[key] as unknown[]).forEach((child, i) => sourcesOf(child, `${path}/${key}/${i}`, out));
  return out;
}

describe('the production catalogs (dmmap-daggerheart)', () => {
  it('are one folder per category with a version-2 _category.json and one file per entry, named by the entry id', () => {
    const sources = catalogSources(CATALOG_DIRECTORY);
    expect(sources.map(source => [source.category, source.kind, source.ignored])).toEqual(CATEGORIES.map(name => [name, 'folder', undefined]));
    for (const source of sources) {
      const header = JSON.parse(readFileSync(`${CATALOG_ROOT}${source.category}/${CATEGORY_FILE}`, 'utf8')) as Record<string, unknown>;
      expect([header.format, header.version, header.category], source.category).toEqual(['dmmap-daggerheart', 2, source.category]);
      const folder = readCategoryFolder(source.path);
      expect(folder.entries.map(entry => entry.stem), source.category).toEqual(header.order);
      for (const entry of folder.entries) expect(entry.stem, source.category).toBe((entry.value as { id: string }).id);
      expect(readdirSync(source.path).filter(name => !name.endsWith('.json')), source.category).toEqual([]);
    }
  });

  it('validate with the strict loader and the live loader, and hold v2 automation sources only', () => {
    for (const category of CATEGORIES) {
      const catalog = readCatalog(CATALOG_DIRECTORY, category) as { entries: unknown[] };
      const v1 = catalog.entries.flatMap((entry, i) => sourcesOf(entry, `/entries/${i}`))
        .filter(([, automation]) => !isObject(automation) || !Object.hasOwn(automation, 'rules')).map(([path]) => path);
      expect(v1, `${category}: v1 automation sources`).toEqual([]);
      expect(() => loadCatalogSources(catalog), category).not.toThrow();
      const loaded = loadCompendiumFile(structuredClone(catalog) as never, category);
      expect(loaded.problems, category).toEqual([]);
      expect(loaded.sources.every(source => source.status === 'v2' && source.route === 'v2'), category).toBe(true);
    }
  });

  it('pass the check the catalog editor runs before it saves an entry', () => {
    const failing = catalogFiles().flatMap(file => validateEntry(file.category, file.entry)
      .map(diagnostic => `${file.category}/${file.stem}: ${diagnostic.path} ${diagnostic.message}`));
    expect(failing).toEqual([]);
  });

  it('are in the format the host writes, so a save never changes another file', () => {
    const differing: string[] = [];
    for (const file of catalogFiles()) {
      const bytes = readFileSync(`${CATALOG_ROOT}${file.category}/${file.stem}.json`, 'utf8');
      if (fileText(bytes, JSON.parse(bytes)) !== bytes || bytes.includes('\r\r\n')) differing.push(`${file.category}/${file.stem}`);
    }
    for (const category of CATEGORIES) {
      const bytes = readFileSync(`${CATALOG_ROOT}${category}/${CATEGORY_FILE}`, 'utf8');
      if (entryTextWith(JSON.parse(bytes), bytes.includes('\r\n') ? '\r\n' : '\n') !== bytes) differing.push(`${category}/_category`);
    }
    expect(differing).toEqual([]);
  });
});

describe('the production texts (dmmap-daggerheart/texts.json)', () => {
  it('hold exactly the keys of texts-keys.json, each with only its allowed placeholders', () => {
    const file = JSON.parse(readFileSync(SHIPPED_TEXTS_FILE, 'utf8')) as unknown;
    expect(textsFileProblems(file)).toEqual([]);
    expect(() => TextCatalog.from(file, SHIPPED_TEXTS_FILE)).not.toThrow();
  });
});
