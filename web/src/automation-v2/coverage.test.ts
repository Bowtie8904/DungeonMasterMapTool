import { readdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { loadCatalogSources } from './catalog';

const catalogDirectory = fileURLToPath(new URL('../../../dmmap-daggerheart/', import.meta.url));
const baselinePath = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/coverage-baseline.json', import.meta.url));
const baseline = JSON.parse(readFileSync(baselinePath, 'utf8')) as { converted: number; automationEntries: number };

function coverage() {
  let automationEntries = 0;
  let converted = 0;
  const unsupported: Array<{ catalog: string; entryId: string; diagnostic: string; fields: string; owners: string }> = [];
  for (const file of readdirSync(catalogDirectory).filter(name => name.endsWith('.json')).sort()) {
    const raw = JSON.parse(readFileSync(`${catalogDirectory}${file}`, 'utf8')) as Record<string, unknown>;
    for (const entry of (raw.entries as unknown[] ?? [])) {
      if (!JSON.stringify(entry).includes('"automation"')) continue;
      automationEntries++;
      const { legacy } = loadCatalogSources({ ...raw, entries: [entry] });
      if (!legacy.length) { converted++; continue; }
      const diagnostics = legacy.flatMap(source => source.diagnostics);
      const fields = [...new Set(legacy.flatMap(source => source.fields))];
      const owners = [...new Set(legacy.flatMap(source => source.owners))];
      unsupported.push({
        catalog: file,
        entryId: entry && typeof entry === 'object' && 'id' in entry ? String(entry.id) : '?',
        diagnostic: diagnostics[0]?.message ?? 'No conversion diagnostic',
        fields: fields.join(', ') || '(no inventory field path)',
        owners: owners.join(', '),
      });
    }
  }
  return { automationEntries, converted, unsupported };
}

describe('maintained catalog conversion coverage', () => {
  it('converts only fully supported automation entries and identifies every remaining owner', () => {
    const result = coverage();
    const report = result.unsupported.map(item =>
      `${item.catalog} :: ${item.entryId} :: ${item.diagnostic} :: fields=${item.fields} :: owner=${item.owners}`).join('\n');
    console.info(`Maintained catalog conversion coverage: ${result.converted}/${result.automationEntries} converted.\n`
      + `Unsupported automation entries and owners (${result.unsupported.length}):\n${report}`);
    expect(result.automationEntries, `Automation-bearing entry count changed unexpectedly.\n${report}`)
      .toBe(baseline.automationEntries);
    expect(result.converted, `Converted ${result.converted}/${result.automationEntries}; unsupported entries:\n${report}`)
      .toBeGreaterThanOrEqual(baseline.converted);
    expect(result.unsupported.every(item => item.owners.length > 0),
      `Every unconverted entry must have a backlog owner:\n${report}`).toBe(true);
    expect(result.unsupported.filter(item => item.owners.split(', ').includes('A2')).map(item => item.entryId),
      `Rejections owned by the finished task A2 are converter gaps:\n${report}`).toEqual([]);
  });
});
