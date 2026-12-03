// Task Q2: host-side stored copies. DM effects are converted by the host (DmCustomEffects.migrateStored) exactly where the
// browser's converter would convert them; customized copies are converted by the DM compendium and rewritten by the host.
import { readFileSync } from 'node:fs';
import { describe, expect, it, vi } from 'vitest';
import { convertV1DmEffect } from '../automation-v2/convert-v1';
import { automationKind } from '../automation-v2/catalog';
import { loadCompendiumFile } from './catalog-loader';
import { convertCustomizedCopies, customizedCopyConversions } from './customized-copies';
import { createVariant, type CatalogObject } from '../catalog-fields';

const fixture = JSON.parse(readFileSync(new URL('../../../src/test/resources/daggerheart/automation-v2/q2-stored-dm-effects.json', import.meta.url), 'utf8')) as {
  cases: Array<{ name: string; v1: unknown; v2: unknown; staysV1?: boolean }>;
};

describe('saved v1 DM effects (Q2)', () => {
  it.each(fixture.cases.map(c => [c.name, c] as const))('%s: the browser converter agrees with the host', (_name, c) => {
    if (c.staysV1) expect(() => convertV1DmEffect(c.v1)).toThrow();
    else expect(convertV1DmEffect(c.v1)).toEqual(c.v2);
  });
});

const drink = { actions: [{ id: 'use', label: 'Drink', cost: { hope: 1 } }] };
const v2Of = (automation: unknown) => {
  const load = loadCompendiumFile({ format: 'dmmap-daggerheart', version: 1, category: 'items', entries: [{ id: 'x', name: 'X', automation }] }, 'items', { convert: true });
  return (load.file.entries[0] as unknown as { automation: unknown }).automation;
};

function catalog(): CatalogObject {
  const base = { id: 'potion', name: 'Potion', text: 'Heal.', automation: v2Of(drink) } as CatalogObject;
  const v1Base = { id: 'potion', name: 'Potion', text: 'Heal.', automation: drink } as unknown as CatalogObject;
  const copy = createVariant(v1Base, 'Red Potion', [base]);
  return {
    format: 'dmmap-daggerheart', version: 1, category: 'items', label: 'Items',
    entries: [
      base,
      copy,
      { id: 'rope', name: 'Rope', automation: drink } as unknown as CatalogObject,
      { id: 'warded', name: 'Warded Potion', variantOf: 'potion', // An effect preserved by a mitigation (task L2c's effect options) does not convert yet (L1 converts the reduction itself).
        automation: { mitigation: [{ id: 'm', label: 'Ward', reduce: 1, preserveEffect: 'Ward' }] } } as unknown as CatalogObject,
      { id: 'resting', name: 'Resting Potion', variantOf: 'potion',
        // Task RD1: the rest dialog runs a plain v2 downtime action; one with a sent roll (which v1's rest ignores) stays held.
        automation: { actions: [{ id: 'rest', label: 'Rest', timing: 'downtime', sendRoll: { dice: '1d6', label: 'Rest' } }] } } as unknown as CatalogObject,
      { id: 'blue', name: 'Blue Potion', variantOf: 'potion', automation: v2Of(drink) } as CatalogObject,
    ],
  };
}

describe('customized copies (Q2)', () => {
  it('converts a v1 copy as a whole entry and leaves maintained entries, v2 copies and unconvertible copies alone', () => {
    const file = catalog();
    const before = structuredClone(file);
    const { conversions, reports } = customizedCopyConversions(file, 'items');
    expect(file).toEqual(before);
    expect(reports.map(report => [report.id, report.status])).toEqual([['red-potion', 'converted'], ['warded', 'legacy'], ['resting', 'held']]);
    expect(reports[1].reason).toMatch(/cannot convert/);
    expect(conversions).toHaveLength(1);
    expect(conversions[0].id).toBe('red-potion');
    expect(conversions[0].from).toEqual((file.entries as CatalogObject[])[1].automation);
    expect(automationKind(conversions[0].automation)).toBe('v2');
    // The rewritten file loads with the copy as v2 in the live (non-converting) loader, as the host reads it.
    const rewritten = structuredClone(file);
    (rewritten.entries as CatalogObject[])[1].automation = conversions[0].automation as CatalogObject;
    const live = loadCompendiumFile(rewritten, 'items');
    // Task M2: only the copy left v1 (unconvertible) is reported; it runs nowhere. The held copy converts on load.
    expect(live.problems.map(problem => [problem.entryId, problem.diagnostics[0].code])).toEqual([['warded', 'v1-source']]);
    expect(live.sources.find(source => source.entryId === 'red-potion')?.status).toBe('v2');
    // Idempotent: the rewritten file has nothing left to convert.
    expect(customizedCopyConversions(rewritten, 'items').conversions).toEqual([]);
  });

  it('keeps a copy on v1 when it declares a global pool a v2 entry of the file declares', () => {
    const file = catalog();
    const pool = { resources: [{ id: 'charges', label: 'Charges', max: 3 }] };
    const entries = file.entries as CatalogObject[];
    entries[0].automation = v2Of(pool) as CatalogObject;
    entries[1].automation = pool as unknown as CatalogObject;
    const report = customizedCopyConversions(file, 'items').reports.find(item => item.id === 'red-potion');
    expect(report?.status).toBe('legacy');
  });

  it('asks the host to rewrite each file once, with its revision, and never again once converted', async () => {
    const files: Record<string, CatalogObject> = { items: catalog() };
    const posted: Array<{ url: string; data: unknown }> = [];
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    const request = async (url: string, data?: CatalogObject): Promise<Response> => {
      if (data) {
        posted.push({ url, data });
        const body = data as unknown as { conversions: Array<{ id: string; automation: CatalogObject }> };
        for (const conversion of body.conversions)
          (files.items.entries as CatalogObject[]).find(entry => entry.id === conversion.id)!.automation = conversion.automation;
        return new Response('{}');
      }
      const category = /\/api\/dm\/catalog\/([a-z-]+)$/.exec(url)![1];
      if (!files[category]) throw new Error('missing');
      return new Response(JSON.stringify({ file: files[category], revision: 'rev-1' }));
    };
    const first = await convertCustomizedCopies(request);
    expect(first.filter(report => report.status === 'converted').map(report => report.id)).toEqual(['red-potion']);
    expect(posted).toHaveLength(1);
    expect(posted[0].url).toBe('/api/dm/catalog/items/convert');
    expect(posted[0].data).toMatchObject({ revision: 'rev-1' });
    expect(warn).toHaveBeenCalledTimes(2);
    await convertCustomizedCopies(request);
    expect(posted).toHaveLength(1);
    expect(warn).toHaveBeenCalledTimes(2);
    warn.mockRestore();
  });

  it('reports a copy the host refused (changed since it was read) as staying v1', async () => {
    const file = catalog();
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    const request = async (url: string, data?: CatalogObject): Promise<Response> => data
      ? new Response(JSON.stringify({ converted: [], refused: ['red-potion'] }))
      : url.endsWith('/items') ? new Response(JSON.stringify({ file, revision: 'rev-1' })) : Promise.reject(new Error('missing'));
    const reports = await convertCustomizedCopies(request);
    expect(reports.find(report => report.id === 'red-potion')).toMatchObject({ status: 'legacy', reason: 'changed since the conversion was prepared' });
    warn.mockRestore();
  });
});
