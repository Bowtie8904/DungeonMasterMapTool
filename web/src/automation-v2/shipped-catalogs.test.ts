// The guard that replaced `npm run automation:rewrite-catalogs -- --check`. The maintained catalog files are the source of truth
// (user decision 2026-12-04): the DM edits them in the catalog editor, which saves straight into them, and nothing regenerates them.
// Every shipped file must therefore, as it is:
// - validate (the whole category with the strict loader, each entry with the check the editor runs before it saves, and the
//   browser's live loader with no problem; the host side is ShippedCatalogFilesTest.java);
// - be v2 only: a version-2 envelope whose every explicit automation source is a v2 `rules` block (no v1 automation left);
// - be in the host's write format (CE3's PUT, modelled by entry-editor/test-host-format.ts and pinned against the host's own
//   writer by ShippedCatalogFilesTest.java), so the editor's save never produces a diff beyond the edited entry.
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { loadCatalogSources } from './catalog';
import { CATALOG_DIRECTORY, CATEGORIES, CATEGORY_FILE, catalogSources, readCatalog } from './catalog-folders';
import { isObject } from './diagnostics';
import { loadCompendiumFile } from '../daggerheart/catalog-loader';
import { validateEntry } from '../entry-editor/checks';
import { catalogFiles, CATALOG_ROOT } from '../entry-editor/test-catalog';
import { entryTextWith, fileText } from '../entry-editor/test-host-format';

/** The explicit automation sources of an entry (its own, its features' and spells', depth first), by JSON Pointer. */
function sourcesOf(source: unknown, path: string, out: Array<[string, unknown]> = []): Array<[string, unknown]> {
  if (!isObject(source)) return out;
  if (source.automation !== undefined) out.push([`${path}/automation`, source.automation]);
  for (const key of ['features', 'spells'] as const)
    if (Array.isArray(source[key])) (source[key] as unknown[]).forEach((child, i) => sourcesOf(child, `${path}/${key}/${i}`, out));
  return out;
}

describe('the shipped catalog files (the source of truth)', () => {
  it('are the nine category folders, each with a version-2 envelope', () => {
    const sources = catalogSources(CATALOG_DIRECTORY);
    expect(sources.map(source => [source.category, source.kind])).toEqual(CATEGORIES.map(category => [category, 'folder']));
    for (const category of CATEGORIES) {
      const header = JSON.parse(readFileSync(`${CATALOG_ROOT}${category}/${CATEGORY_FILE}`, 'utf8')) as Record<string, unknown>;
      expect([header.format, header.version, header.category], category).toEqual(['dmmap-daggerheart', 2, category]);
    }
  });

  it('validate with the strict loader and the live loader, and hold v2 automation sources only', () => {
    let sources = 0;
    for (const category of CATEGORIES) {
      const catalog = readCatalog(CATALOG_DIRECTORY, category) as { entries: unknown[] };
      const v1 = catalog.entries.flatMap((entry, i) => sourcesOf(entry, `/entries/${i}`))
        .filter(([, automation]) => !isObject(automation) || !Object.hasOwn(automation, 'rules')).map(([path]) => path);
      expect(v1, `${category}: v1 automation sources`).toEqual([]);
      // A version-2 envelope rejects any v1 source; the strict loader throws on any invalid v2 source.
      const { legacy } = loadCatalogSources(catalog);
      expect(legacy, category).toEqual([]);
      const loaded = loadCompendiumFile(structuredClone(catalog) as never, category);
      expect(loaded.problems, category).toEqual([]);
      expect(loaded.sources.every(source => source.status === 'v2' && source.route === 'v2'), category).toBe(true);
      sources += loaded.sources.length;
    }
    expect(sources).toBeGreaterThan(1000);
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
      if (fileText(bytes, JSON.parse(bytes)) !== bytes) differing.push(`${file.category}/${file.stem}`);
      expect(bytes.includes('\r\r\n'), `${file.category}/${file.stem}`).toBe(false);
    }
    for (const category of CATEGORIES) {
      const bytes = readFileSync(`${CATALOG_ROOT}${category}/${CATEGORY_FILE}`, 'utf8');
      if (entryTextWith(JSON.parse(bytes), bytes.includes('\r\n') ? '\r\n' : '\n') !== bytes) differing.push(`${category}/_category`);
    }
    expect(differing).toEqual([]);
  });
});
