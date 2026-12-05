// No test may depend on the production data in dmmap-daggerheart/ (its catalogs or its texts.json wording): tests use the test
// catalogs and texts in src/test/resources/test-catalogs (test-support/test-catalogs.ts). The only exception is
// production-data-validity.test.ts, which checks that the production files are valid and nothing about their content. Any other
// test file or test helper that refers to the production folder or to the production paths of the code fails here.
import { readdirSync, readFileSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

const web = fileURLToPath(new URL('..', import.meta.url));
const src = join(web, 'src');

/** Files allowed to refer to the production data: the validity test and this guard. */
const EXEMPT = new Set(['src/production-data-validity.test.ts', 'src/production-data-guard.test.ts']);

// The folder by name, the removed production helpers by module name, the code's own paths into the folder, and the shipped
// texts installed by default.
const REFERENCE = /dmmap-daggerheart(?![-\w])|catalog-fixtures|entry-catalog|CATALOG_DIRECTORY|SHIPPED_TEXTS_FILE|installTextsFile\(\s*\)/g;

/** Whether `text` refers to the production data; the catalog format name (`format: 'dmmap-daggerheart'`) does not count. */
export function referencesProductionData(text: string): boolean {
  for (const match of text.matchAll(REFERENCE)) {
    if (match[0] !== 'dmmap-daggerheart') return true;
    const before = text.slice(Math.max(0, match.index! - 40), match.index!);
    if (!/format|CATALOG_FORMAT/.test(before)) return true;
  }
  return false;
}

/** The test files, the test helpers in test-support/ and the test setup. */
function testFiles(folder: string, out: string[] = []): string[] {
  for (const entry of readdirSync(folder, { withFileTypes: true })) {
    const path = join(folder, entry.name);
    if (entry.isDirectory()) testFiles(path, out);
    else if (entry.name.endsWith('.test.ts') || entry.name === 'test-setup.ts' || /[\\/]test-support[\\/].+\.ts$/.test(path)) out.push(path);
  }
  return out;
}

const relativePath = (path: string) => relative(web, path).replace(/\\/g, '/');

describe('production data in tests', () => {
  it('only the validity test reads the production data', () => {
    const files = testFiles(src).map(relativePath).sort();
    expect(files).toContain('src/production-data-validity.test.ts');
    expect(files.filter(file => !EXEMPT.has(file) && referencesProductionData(readFileSync(join(web, file), 'utf8')))).toEqual([]);
  });

  it('recognises references to the production data but not the catalog format name', () => {
    expect(referencesProductionData(`import { liveCatalog } from './test-support/catalog-fixtures';`)).toBe(true);
    expect(referencesProductionData(`import { catalogFiles } from './test-support/entry-catalog';`)).toBe(true);
    expect(referencesProductionData(`readCatalog(CATALOG_DIRECTORY, 'items')`)).toBe(true);
    expect(referencesProductionData(`installTextsFile();`)).toBe(true);
    expect(referencesProductionData(`installTextsFile(TEST_TEXTS_FILE);`)).toBe(false);
    expect(referencesProductionData(`new URL('../../../dmmap-daggerheart/texts.json', import.meta.url)`)).toBe(true);
    expect(referencesProductionData(`({ format: 'dmmap-daggerheart', version: 2 })`)).toBe(false);
    expect(referencesProductionData(`{"format":"dmmap-daggerheart-texts"}`)).toBe(false);
  });
});
