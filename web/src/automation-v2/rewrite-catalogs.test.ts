import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { loadCatalogSources } from './catalog';
import {
  ARCHIVE_PATH, CATALOG_DIRECTORY, HOLD_BACK_RULES, catalogFiles, planRewrite, readArchive, restoreV1Catalog, rewriteCatalogText, sameText,
} from './rewrite-catalogs';

// Task R3: the maintained catalogs hold every converting entry as v2, written by `npm run automation:rewrite-catalogs`.
// This is the stale check CI runs: it fails when a converter change (a later conversion merge) makes the catalogs or the v1
// archive out of date. Fix it by rerunning the script in `web` and committing its output.

const plan = planRewrite();

describe('maintained catalog rewrite (R3)', () => {
  it('is up to date with the converter (rerun `npm run automation:rewrite-catalogs` in web)', () => {
    const stale = plan.files.filter(item => item.before !== item.after).map(item => item.file);
    expect(stale, 'Catalogs out of date with the converter; run `npm run automation:rewrite-catalogs` in web').toEqual([]);
    expect(sameText(plan.archiveBefore, plan.archiveAfter), `${ARCHIVE_PATH} is out of date; rerun the script`).toBe(true);
  });

  it('writes every converting entry as v2 except the named hold-backs, exactly as the coverage test counts them', () => {
    const archive = readArchive();
    let converting = 0;
    let rewritten = 0;
    let held = 0;
    for (const file of catalogFiles()) {
      const v1 = restoreV1Catalog(JSON.parse(readFileSync(`${CATALOG_DIRECTORY}${file}`, 'utf8')) as { entries: unknown[] }, archive[file]);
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
    expect(held).toBeGreaterThan(0);
    for (const item of plan.files) for (const text of item.held)
      expect(HOLD_BACK_RULES.some(rule => text.endsWith(`(${rule.reason})`)), text).toBe(true);
  });

  it('leaves every entry it does not rewrite byte-identical and keeps the envelope at version 1', () => {
    const archive = readArchive();
    for (const item of plan.files) {
      const live = JSON.parse(item.after) as { version: number; entries: Array<Record<string, unknown>> };
      expect(live.version).toBe(1);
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
    const text = readFileSync(`${CATALOG_DIRECTORY}${file}`, 'utf8');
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
  });

  it('keeps each file\'s line endings and one-space indentation', () => {
    for (const item of plan.files) {
      expect(item.after.includes('\r\n')).toBe(item.before.includes('\r\n'));
      const normalized = item.after.replace(/\r\n/g, '\n');
      // The rewritten files are still exactly JSON.stringify(_, null, 1) where the originals were.
      if (normalized === `${JSON.stringify(JSON.parse(normalized), null, 1)}\n`) continue;
      expect(['armor.json', 'classes.json', 'domain-cards.json', 'weapons.json'], item.file).toContain(item.file);
    }
  });
});
