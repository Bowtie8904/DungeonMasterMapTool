// The test-owned catalogs and texts (src/test/resources/test-catalogs) stay usable: every entry validates as a production entry
// must, and the test texts cover every key of texts-keys.json. TestCatalogsTest.java checks the same on the host.
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { loadCatalogSources } from './automation/catalog';
import { catalogSources, CATEGORIES } from './automation/catalog-folders';
import { loadCompendiumFile } from './daggerheart/catalog-loader';
import { textsFileProblems } from './daggerheart/text-catalog';
import { validateEntry } from './entry-editor/checks';
import { TEST_CATALOG_ROOT, TEST_TEXTS_FILE, testCatalog, testCatalogFiles, testEntry } from './test-support/test-catalogs';

const GENERATOR = 'node web/scripts/generate-test-texts.mjs';

describe('the test catalogs', () => {
  it('are one folder per category, read as the host serves them', () => {
    expect(catalogSources(TEST_CATALOG_ROOT).map(source => [source.category, source.kind])).toEqual(CATEGORIES.map(name => [name, 'folder']));
    for (const category of CATEGORIES) expect(testCatalog(category)).toMatchObject({ format: 'dmmap-daggerheart', version: 2, category });
  });

  it('validate with the strict loader, the live loader and the editor check', () => {
    for (const category of CATEGORIES) {
      const catalog = testCatalog(category);
      expect(() => loadCatalogSources(catalog as never), category).not.toThrow();
      expect(loadCompendiumFile(catalog, category).problems, category).toEqual([]);
    }
    const failing = testCatalogFiles().flatMap(file => validateEntry(file.category, file.entry)
      .map(diagnostic => `${file.category}/${file.stem}: ${diagnostic.path} ${diagnostic.message}`));
    expect(failing).toEqual([]);
  });

  it('name a missing entry clearly', () => {
    expect(() => testEntry('items', 'no-such-entry')).toThrow('The test catalog items has no entry "no-such-entry"');
  });
});

describe('the test texts', () => {
  it(`hold every key of texts-keys.json with its placeholders (rerun \`${GENERATOR}\` after changing the key list)`, () => {
    const problems = textsFileProblems(JSON.parse(readFileSync(TEST_TEXTS_FILE, 'utf8')));
    expect(problems, `The test texts ${TEST_TEXTS_FILE} do not match texts-keys.json. Run \`${GENERATOR}\` from the project root.`).toEqual([]);
  });
});
