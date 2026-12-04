import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { loadCatalogSources } from './catalog';
import { catalogFiles, v1Catalog } from '../catalog-fixtures';
import { readArchive } from './v1-archive';

// Converter coverage over the frozen v1 archive: how many of the archived v1 entries (the maintained catalogs as they were before
// task R3) the converter converts whole. The catalog files themselves are the source of truth (user decision 2026-12-04) and are
// checked by shipped-catalogs.test.ts; an entry the DM automates in the catalog editor has no v1 original and is not counted here.
const baselinePath = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/coverage-baseline.json', import.meta.url));
const baseline = JSON.parse(readFileSync(baselinePath, 'utf8')) as { converted: number; automationEntries: number };

function coverage() {
  const archive = readArchive();
  let automationEntries = 0;
  let converted = 0;
  const unsupported: Array<{ catalog: string; entryId: string; diagnostic: string; fields: string; owners: string }> = [];
  for (const file of catalogFiles()) {
    const raw = v1Catalog<Record<string, unknown> & { entries: Array<Record<string, unknown>> }>(file);
    for (const entry of raw.entries) {
      if (!archive[file]?.[String(entry.id)]) continue;
      automationEntries++;
      const { legacy } = loadCatalogSources({ ...raw, entries: [entry] });
      if (!legacy.length) { converted++; continue; }
      const diagnostics = legacy.flatMap(source => source.diagnostics);
      const fields = [...new Set(legacy.flatMap(source => source.fields))];
      const owners = [...new Set(legacy.flatMap(source => source.owners))];
      unsupported.push({
        catalog: file,
        entryId: String(entry.id),
        diagnostic: diagnostics[0]?.message ?? 'No conversion diagnostic',
        fields: fields.join(', ') || '(no inventory field path)',
        owners: owners.join(', '),
      });
    }
  }
  return { automationEntries, converted, unsupported };
}

describe('converter coverage of the archived v1 catalog entries', () => {
  it('converts every archived v1 entry whole and identifies the owner of any that does not', () => {
    const result = coverage();
    const report = result.unsupported.map(item =>
      `${item.catalog} :: ${item.entryId} :: ${item.diagnostic} :: fields=${item.fields} :: owner=${item.owners}`).join('\n');
    console.info(`Archived v1 entry conversion coverage: ${result.converted}/${result.automationEntries} converted.\n`
      + `Unsupported automation entries and owners (${result.unsupported.length}):\n${report}`);
    expect(result.automationEntries, `Archived v1 entry count changed unexpectedly.\n${report}`).toBe(baseline.automationEntries);
    expect(result.converted, `Converted ${result.converted}/${result.automationEntries}; unsupported entries:\n${report}`)
      .toBeGreaterThanOrEqual(baseline.converted);
    expect(result.unsupported.every(item => item.owners.length > 0),
      `Every unconverted entry must have a backlog owner:\n${report}`).toBe(true);
    expect(result.unsupported.filter(item => item.owners.split(', ').includes('A2')).map(item => item.entryId),
      `Rejections owned by the finished task A2 are converter gaps:\n${report}`).toEqual([]);
  });
});
