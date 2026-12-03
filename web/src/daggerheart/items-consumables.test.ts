// The archived v1 item and consumable catalogs. The v1 actions, roll options, mitigations and rest benefits these entries ran on the
// sheet are retired (task M2), and so are v1 attachments (task M2c: z4-remaining.test.ts covers v2 attachments).
import { v1CatalogText } from '../catalog-fixtures';
import { describe, expect, it } from 'vitest';
import type { Automation } from '../automation-v2/v1-types';

type Entry = { id: string; name: string; text: string; automation?: Automation };
const load = (file: string): Entry[] => JSON.parse(v1CatalogText(file)).entries;
const items = load('items');
const consumables = load('consumables');
const rules = (list: Entry[], name: string) => structuredClone(list.find(e => e.name === name)!.automation!);

describe('item and consumable catalog', () => {
  it('gives every consumable an executable automation', () => {
    const missing = consumables.filter(e => {
      const a = e.automation;
      return !a || !(a.actions?.length || a.rollOptions?.length || a.rest?.passives?.length || a.mitigation?.length || a.deathMove);
    }).map(e => e.name);
    expect(missing).toEqual([]);
  });

  it('only references custom resources that the entry declares', () => {
    const builtIn = new Set(['hp', 'stress', 'hope', 'armor', 'gold', 'scars', 'permanentHp']);
    const problems: string[] = [];
    for (const e of [...items, ...consumables]) {
      const declared = new Set((e.automation?.resources ?? []).map(r => r.id));
      const json = JSON.stringify(e.automation ?? {});
      for (const m of json.matchAll(/"resource":"([^"]+)"/g)) if (!builtIn.has(m[1]) && !declared.has(m[1])) problems.push(`${e.name}: ${m[1]}`);
      for (const m of json.matchAll(/"cost":\{([^}]*)\}/g))
        for (const key of [...m[1].matchAll(/"([^"]+)":/g)].map(k => k[1])) if (!builtIn.has(key) && !declared.has(key)) problems.push(`${e.name}: cost ${key}`);
    }
    expect(problems).toEqual([]);
  });

  it('recipes craft existing catalog consumables', () => {
    const recipes = items.flatMap(e => (e.automation?.actions ?? []).filter(a => a.downtime?.craft).map(a => ({ name: e.name, craft: a.downtime!.craft!, timing: a.timing })));
    expect(recipes.map(r => r.name).sort()).toEqual(['Minor Health Potion Recipe', 'Minor Stamina Potion Recipe', 'Mythic Dust Recipe', 'Vial of Darksmoke Recipe']);
    for (const r of recipes) {
      expect(consumables.some(e => e.id === r.craft), r.craft).toBe(true);
      expect(r.timing).toBe('downtime');
    }
  });

  it('no longer burns uses or stock on buttons that only duplicate mitigation', () => {
    expect(rules(items, 'Ring of Resistance').actions).toBeUndefined();
    expect(rules(consumables, 'Mirror of Marigold').actions).toBeUndefined();
    expect(rules(items, 'Veilcloak').uses).toBeUndefined();
    expect(rules(items, 'Warp Pendant').actions![0].cost).toEqual({ stress: 1 });
  });
});

