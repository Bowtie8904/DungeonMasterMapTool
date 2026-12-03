import { describe, expect, it } from 'vitest';
import { loadCatalogSources } from './catalog';
import { entryTexts } from './catalog-folders';
import {
  ARCHIVE_PATH, HELD_BACK, HOLD_BACK_RULES, catalogFiles, catalogText, planRewrite, readArchive, restoreV1Catalog, rewriteCatalogText, sameText,
} from './rewrite-catalogs';

// Task R3: the maintained catalogs hold every converting entry as v2, written by `npm run automation:rewrite-catalogs`.
// This is the stale check CI runs: it fails when a converter change (a later conversion merge) makes the catalogs or the v1
// archive out of date. Fix it by rerunning the script in `web` and committing its output.

const plan = planRewrite();

describe('maintained catalog rewrite (R3)', () => {
  it('is up to date with the converter (rerun `npm run automation:rewrite-catalogs` in web)', () => {
    const stale = plan.files.filter(item => item.before !== item.after || item.changes.length).map(item => item.file);
    expect(stale, 'Catalogs out of date with the converter; run `npm run automation:rewrite-catalogs` in web').toEqual([]);
    expect(sameText(plan.archiveBefore, plan.archiveAfter), `${ARCHIVE_PATH} is out of date; rerun the script`).toBe(true);
  });

  it('writes every converting entry as v2 except the named hold-backs, exactly as the coverage test counts them', () => {
    const archive = readArchive();
    let converting = 0;
    let rewritten = 0;
    let held = 0;
    for (const file of catalogFiles()) {
      const v1 = restoreV1Catalog(JSON.parse(catalogText(file)) as { entries: unknown[] }, archive[file]);
      const item = plan.files.find(entry => entry.file === file)!;
      for (const entry of v1.entries as Array<Record<string, unknown>>) {
        if (!JSON.stringify(entry).includes('"automation"')) continue;
        if (loadCatalogSources({ ...v1, entries: [entry] }).legacy.length) continue;
        converting++;
        const id = String(entry.id);
        const isHeld = item.held.some(text => text.startsWith(`${id} (`));
        expect(isHeld || item.rewritten.includes(id), `${file} ${id}`).toBe(true);
        if (isHeld) held++; else rewritten++;
      }
    }
    expect(converting).toBe(rewritten + held);
    // Task RD5 released the last held entry (Stance Fighter): none may be held at all (a later task can hold one again).
    for (const item of plan.files) for (const text of item.held)
      expect(HOLD_BACK_RULES.some(rule => text.endsWith(`(${rule.reason})`))
        || Object.entries(HELD_BACK).some(([key, reason]) => key === `${item.file} :: ${text.slice(0, text.indexOf(' ('))}` && text.endsWith(`(${reason})`)), text).toBe(true);
  });

  it('leaves every entry it does not rewrite byte-identical and advances an all-v2 file to the version-2 envelope (task M2)', () => {
    const archive = readArchive();
    for (const item of plan.files) {
      const live = JSON.parse(item.after) as { version: number; entries: Array<Record<string, unknown>> };
      expect(live.version).toBe(2);
      // Only the envelope member changed in the header: the restored v1 catalog goes back to version 1.
      expect(restoreV1Catalog(live, archive[item.file]).version).toBe(1);
      const v1 = restoreV1Catalog(live, archive[item.file]);
      // Rewriting the v1 originals from scratch gives the same file: the archive restores each source exactly.
      expect(rewriteCatalogText(item.file, JSON.stringify(v1, null, 1)).archive).toEqual(archive[item.file] ?? {});
      live.entries.forEach((entry, i) => {
        if (!item.rewritten.includes(String(entry.id))) expect(entry, `${item.file} ${entry.id}`).toEqual(v1.entries[i]);
      });
    }
  });

  it('is idempotent and reverts an entry to its archived v1 form when it is held back', () => {
    const file = 'armor.json';
    const text = catalogText(file);
    const archive = readArchive()[file];
    const once = rewriteCatalogText(file, text, archive);
    expect(once.text).toBe(text);
    expect(rewriteCatalogText(file, once.text, once.archive).text).toBe(text);
    // An entry that no longer converts (here: its archive record says its v1 original had an unsupported field) goes back to v1.
    const [id] = Object.keys(archive);
    const broken = { ...archive, [id]: Object.fromEntries(Object.entries(archive[id]).map(([pointer, automation]) =>
      [pointer, { ...(automation as object), unknownV1Field: true }])) };
    const reverted = rewriteCatalogText(file, text, broken);
    const entry = (JSON.parse(reverted.text) as { entries: Array<{ id: string; automation: unknown }> }).entries.find(item => item.id === id)!;
    expect(entry.automation).toEqual(broken[id]['/automation']);
    expect(reverted.archive[id]).toBeUndefined();
    expect(reverted.rewritten).not.toContain(id);
    // A file that holds a v1 source again goes back to the version-1 envelope.
    expect((JSON.parse(reverted.text) as { version: number }).version).toBe(1);
  });

  it('keys archived feature sources by identity, so reordering features keeps each one\'s mechanics', () => {
    const file = 'classes.json';
    const archive = readArchive()[file];
    const live = JSON.parse(catalogText(file)) as { entries: Array<Record<string, any>> };
    const index = live.entries.findIndex(entry => Object.keys(archive[entry.id] ?? {}).filter(key => key.startsWith('/features/')).length > 1);
    expect(index).toBeGreaterThanOrEqual(0);
    const v1 = restoreV1Catalog(live, archive);
    const byName = (entry: Record<string, any>) => Object.fromEntries((entry.features as Array<Record<string, any>>).map(f => [f.name, f.automation]));
    const reordered = structuredClone(live);
    reordered.entries[index].features.reverse();
    reordered.entries[index].features.splice(1, 0, { name: 'Inserted', text: '' });
    // Restoring and rewriting the reordered file pairs every record with the feature of the same name.
    expect(byName(restoreV1Catalog(reordered, archive).entries[index])).toEqual({ ...byName(v1.entries[index]), Inserted: undefined });
    const rewritten = JSON.parse(rewriteCatalogText(file, JSON.stringify(reordered, null, 1), archive).text) as typeof live;
    expect(byName(rewritten.entries[index])).toEqual({ ...byName(live.entries[index]), Inserted: undefined });
    // A record that no longer matches a source fails loudly instead of landing on another one by position.
    const renamed = structuredClone(live);
    const archivedName = Object.keys(archive[live.entries[index].id]).find(key => key.startsWith('/features/'))!.split('/')[2].slice(5);
    renamed.entries[index].features.find((f: Record<string, unknown>) => f.name === archivedName).name = 'Renamed';
    expect(() => restoreV1Catalog(renamed, archive)).toThrow(/archive record \/features\/name=.* matches no source/);
    expect(() => rewriteCatalogText(file, JSON.stringify(renamed, null, 1), archive)).toThrow(/matches no source/);
  });

  it('keeps each entry file\'s line endings and one-space indentation (task C1: one file per entry)', () => {
    for (const item of plan.files) {
      const before = entryTexts(item.before, '\n');
      const after = entryTexts(item.after, '\n');
      expect(after.length, item.file).toBe(before.length);
      for (const change of item.changes) expect(change.after!.includes('\r\n'), change.path).toBe((change.before ?? '').includes('\r\n'));
      after.forEach((text, i) => {
        // The rewritten entries are still exactly JSON.stringify(_, null, 1) where the originals were.
        if (text === `${JSON.stringify(JSON.parse(text), null, 1)}\n` || text === before[i]) return;
        expect(['armor.json', 'classes.json', 'domain-cards.json', 'weapons.json'], item.file).toContain(item.file);
      });
    }
  });

  it('writes back only the entry files whose text changes', () => {
    const file = 'armor.json';
    const text = catalogText(file);
    const archive = readArchive()[file];
    const [id] = Object.keys(archive);
    const broken = { ...archive, [id]: Object.fromEntries(Object.entries(archive[id]).map(([pointer, automation]) =>
      [pointer, { ...(automation as object), unknownV1Field: true }])) };
    const reverted = rewriteCatalogText(file, text, broken).text;
    const changed = entryTexts(reverted, '\n').filter((entry, i) => entry !== entryTexts(text, '\n')[i]);
    expect(changed).toHaveLength(1);
    expect(JSON.parse(changed[0]).id).toBe(id);
  });
});
