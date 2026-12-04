// No test may depend on the production data in dmmap-daggerheart/ (its catalogs or its texts.json wording): tests use the test
// catalogs and texts in src/test/resources/test-catalogs (test-support/test-catalogs.ts). The only exception is
// production-data-validity.test.ts, which checks that the production files are valid and nothing about their content.
//
// production-data-allowlist.json lists the test files not yet moved off the production data. A listed file still gets the shipped
// texts (test-setup.ts). The list only shrinks: remove a file once it no longer references the production helpers and passes
// with the test texts. The guard is in report-only mode while the list is being emptied; set STRICT to true when it is empty.
import { readdirSync, readFileSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

const STRICT = false;

const web = fileURLToPath(new URL('..', import.meta.url));
const src = join(web, 'src');
const ALLOW_LIST = 'src/production-data-allowlist.json';

/** Files allowed to read the production data: the validity test, this guard and the deprecated production helpers. */
const EXEMPT = new Set([
  'src/production-data-validity.test.ts',
  'src/production-data-guard.test.ts',
  'src/test-setup.ts',
  'src/test-support/catalog-fixtures.ts',
  'src/test-support/entry-catalog.ts',
]);

const REFERENCE = /dmmap-daggerheart(?![-\w])|catalog-fixtures|entry-catalog|CATALOG_DIRECTORY|SHIPPED_TEXTS_FILE|text-catalog-node/g;

/** Whether `text` refers to the production data; the catalog format name (`format: 'dmmap-daggerheart'`) does not count. */
export function referencesProductionData(text: string): boolean {
  for (const match of text.matchAll(REFERENCE)) {
    if (match[0] !== 'dmmap-daggerheart') return true;
    const before = text.slice(Math.max(0, match.index! - 40), match.index!);
    if (!/format|CATALOG_FORMAT/.test(before)) return true;
  }
  return false;
}

function testFiles(folder: string, out: string[] = []): string[] {
  for (const entry of readdirSync(folder, { withFileTypes: true })) {
    const path = join(folder, entry.name);
    if (entry.isDirectory()) testFiles(path, out);
    else if (entry.name.endsWith('.test.ts') || (/[\\/]test-support[\\/][^\\/]+\.ts$/.test(path))) out.push(path);
  }
  return out;
}

const relativePath = (path: string) => relative(web, path).replace(/\\/g, '/');

describe('production data in tests', () => {
  const listed = (JSON.parse(readFileSync(join(web, ALLOW_LIST), 'utf8')) as { files: string[] }).files;
  const files = testFiles(src).map(relativePath).sort();
  const referencing = files.filter(file => !EXEMPT.has(file) && referencesProductionData(readFileSync(join(web, file), 'utf8')));

  it('the allow-list is sorted and has no duplicates', () => {
    expect(listed).toEqual([...new Set(listed)].sort());
  });

  it('only allow-listed test files read the production data', () => {
    const unlisted = referencing.filter(file => !listed.includes(file));
    const missing = listed.filter(file => !files.includes(file));
    const report = [
      ...unlisted.map(file => `reads the production data but is not in ${ALLOW_LIST}: ${file}`),
      ...missing.map(file => `listed in ${ALLOW_LIST} but missing (renamed or deleted?): ${file}`),
    ];
    if (!STRICT) {
      if (report.length) console.warn(`Production data guard (report only):\n${report.join('\n')}`);
      console.info(`Production data guard: ${listed.length} test files still allow-listed, ${referencing.length} reference the production data.`);
      return;
    }
    expect(report).toEqual([]);
    expect(listed).toEqual([]);
  });

  it('recognises references to the production data but not the catalog format name', () => {
    expect(referencesProductionData(`import { liveCatalog } from './test-support/catalog-fixtures';`)).toBe(true);
    expect(referencesProductionData(`new URL('../../../dmmap-daggerheart/texts.json', import.meta.url)`)).toBe(true);
    expect(referencesProductionData(`({ format: 'dmmap-daggerheart', version: 2 })`)).toBe(false);
    expect(referencesProductionData(`{"format":"dmmap-daggerheart-texts"}`)).toBe(false);
  });
});
