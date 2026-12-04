// The frozen v1 archive (v1-archive.ts). The catalog files are the source of truth (user decision 2026-12-04), so the converter is
// no longer checked against them: it is checked against its own snapshot. Converting every archived v1 source must still give the
// v2 block recorded in catalog-v1-conversions.json (the output task R3 shipped). After an intended converter change, review and
// rewrite the snapshot with `V1_CONVERSIONS_OUT=1 npx vitest run src/automation-v2/v1-archive.test.ts`; the catalogs stay as they are.
import { readFileSync, writeFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { CATALOG_DIRECTORY, readCatalog } from './catalog-folders';
import { ARCHIVE_PATH, CONVERSIONS_PATH, archiveConversions, readArchive, readConversions, renderConversions, restoreV1Catalog } from './v1-archive';

const archive = readArchive();
const conversions = archiveConversions(archive);
if (process.env.V1_CONVERSIONS_OUT) writeFileSync(CONVERSIONS_PATH, renderConversions(conversions.files));

describe('the converter against the frozen v1 archive', () => {
  it('converts every archived v1 source to the v2 block of its snapshot', () => {
    expect(conversions.skipped, 'archived sources that no longer convert, or whose entry or source the catalog no longer has').toEqual([]);
    const snapshot = readConversions();
    expect(Object.keys(conversions.files)).toEqual(Object.keys(snapshot));
    let compared = 0;
    for (const [file, entries] of Object.entries(snapshot))
      for (const [id, sources] of Object.entries(entries)) {
        expect(conversions.files[file][id], `${file} ${id}`).toEqual(sources);
        compared += Object.keys(sources).length;
      }
    // Every archived source (994 entries, 1,107 sources).
    expect(compared).toBe(Object.values(archive).reduce((count, file) => count + Object.values(file).reduce((n, entry) => n + Object.keys(entry).length, 0), 0));
    expect(Object.values(archive).reduce((count, file) => count + Object.keys(file).length, 0)).toBe(994);
  });

  it('is a fixture only: no maintained catalog is generated from it', () => {
    const note = (JSON.parse(readFileSync(ARCHIVE_PATH, 'utf8')) as { note: string }).note;
    expect(note).toContain('source of truth');
    expect(note).not.toContain('rerun');
  });
});

describe('restoring the v1 catalogs for the v1 and parity tests', () => {
  it('puts the archived v1 originals back into a version-1 envelope and keeps sources without a record as they are', () => {
    const live = readCatalog(CATALOG_DIRECTORY, 'domain-cards') as { version: number; entries: Array<Record<string, any>> };
    const v1 = restoreV1Catalog(live, archive['domain-cards.json']);
    expect(v1.version).toBe(1);
    const card = (catalog: typeof live, id: string) => catalog.entries.find(entry => entry.id === id)!;
    expect(card(v1, 'battle-cry').automation).toEqual(archive['domain-cards.json']['battle-cry']['/automation']);
    // A Soldier's Bond had no v1 automation; the user automated it in the catalog editor (v2, no archive record).
    expect(archive['domain-cards.json']['a-soldiers-bond']).toBeUndefined();
    expect(card(v1, 'a-soldiers-bond').automation).toEqual(card(live, 'a-soldiers-bond').automation);
  });

  it('keys feature sources by identity, so reordering keeps each one\'s mechanics, and skips a record whose source is gone', () => {
    const file = 'classes.json';
    const live = readCatalog(CATALOG_DIRECTORY, 'classes') as { entries: Array<Record<string, any>> };
    const index = live.entries.findIndex(entry => Object.keys(archive[file][entry.id] ?? {}).filter(key => key.startsWith('/features/')).length > 1);
    expect(index).toBeGreaterThanOrEqual(0);
    const byName = (entry: Record<string, any>) => Object.fromEntries((entry.features as Array<Record<string, any>>).map(f => [f.name, f.automation]));
    const v1 = restoreV1Catalog(live, archive[file]);
    const reordered = structuredClone(live);
    reordered.entries[index].features.reverse();
    reordered.entries[index].features.splice(1, 0, { name: 'Inserted', text: '' });
    expect(byName(restoreV1Catalog(reordered, archive[file]).entries[index])).toEqual({ ...byName(v1.entries[index]), Inserted: undefined });
    const renamed = structuredClone(live);
    const archivedName = Object.keys(archive[file][live.entries[index].id]).find(key => key.startsWith('/features/'))!.split('/')[2].slice(5);
    const feature = renamed.entries[index].features.find((f: Record<string, unknown>) => f.name === archivedName);
    feature.name = 'Renamed';
    expect(restoreV1Catalog(renamed, archive[file]).entries[index].features.find((f: Record<string, unknown>) => f.name === 'Renamed').automation)
      .toEqual(feature.automation);
  });
});
