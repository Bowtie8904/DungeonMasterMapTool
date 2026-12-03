// The archived v1 item and consumable catalogs and the core attachments. The v1 actions, roll options, mitigations and rest
// benefits these entries ran on the sheet are retired (task M2), and their tests with them.
import { v1CatalogText } from '../catalog-fixtures';
import { describe, expect, it } from 'vitest';
import { mockCharacter, type CharacterSheet, type InventoryItem, type Weapon } from './data';
import { syncResources, type Automation } from './engine';
import { attachBlocker, attachItem, attachTargets, detachItem } from './attachments';

type Entry = { id: string; name: string; text: string; automation?: Automation };
const load = (file: string): Entry[] => JSON.parse(v1CatalogText(file)).entries;
const items = load('items');
const consumables = load('consumables');
const rules = (list: Entry[], name: string) => structuredClone(list.find(e => e.name === name)!.automation!);

function sheet(mutate?: (c: CharacterSheet) => void): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.hp.on = 0; c.stress.on = 0; c.hope.on = 2; c.armorTrack.on = 0; c.scars = 0; c.permanentHp = 0;
  mutate?.(c);
  syncResources(c);
  return c;
}
function carry(c: CharacterSheet, list: Entry[], name: string, qty = 1): InventoryItem {
  const item: InventoryItem = { name, type: list === consumables ? 'consumable' : 'gear', qty, automation: rules(list, name) };
  c.inventory.push(item);
  syncResources(c);
  return item;
}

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

describe('attachments', () => {
  const plain = (name: string, range = 'Melee'): Weapon => ({ name, slot: 'Primary', damageType: 'phys', trait: 'Strength', range, damage: 'd8', hands: 1, tier: 1 });

  it('attaches Bloodstone to a featureless weapon and detaching restores it', () => {
    const c = sheet(c => { c.activeWeapons = [plain('Broadsword')]; c.carriedWeapons = [{ ...plain('Rapier'), feature: { name: 'Quick', text: '' } }]; });
    const stone = carry(c, items, 'Bloodstone');
    const def = stone.automation!.attach!;
    expect(attachTargets(c, def).map(g => g.name)).toEqual(['Broadsword']);
    attachItem(c, stone, c.activeWeapons[0]);
    expect(c.inventory).not.toContain(stone);
    expect(c.activeWeapons[0].feature?.name).toBe('Brutal');
    expect(c.activeWeapons[0].automation?.damage?.explode).toBe('once');
    detachItem(c, c.activeWeapons[0], 0);
    expect(c.activeWeapons[0].feature).toBeUndefined();
    expect(c.activeWeapons[0].automation).toBeUndefined();
    expect(c.inventory.find(i => i.name === 'Bloodstone')?.qty).toBe(1);
  });

  it('applies gem traits, keeps existing features and checks requirements', () => {
    const c = sheet(c => { c.activeWeapons = [{ ...plain('Longsword'), feature: { name: 'Reliable', text: '' }, automation: { modifiers: [{ roll: 'attack', value: 1 }] } }]; });
    const gem = carry(c, items, 'Gem of Precision');
    const charm = carry(c, items, 'Airblade Charm');
    attachItem(c, gem, c.activeWeapons[0]);
    attachItem(c, charm, c.activeWeapons[0]);
    const w = c.activeWeapons[0];
    expect(w.trait).toBe('Finesse');
    expect(w.feature?.name).toBe('Reliable');
    expect(w.automation?.modifiers).toHaveLength(1);
    expect(w.automation?.rollOptions?.[0].id).toBe('airblade');
    detachItem(c, w, 0);
    expect(w.trait).toBe('Strength');
    expect(w.automation?.rollOptions?.[0].id).toBe('airblade');
    detachItem(c, w, 0);
    expect(w.automation).toEqual({ modifiers: [{ roll: 'attack', value: 1 }] });
    expect(attachBlocker(plain('Shortbow', 'Far'), rules(items, 'Airblade Charm').attach!)).toBe('Requires a Melee weapon.');
    expect(attachBlocker(plain('Broadsword'), rules(items, 'Tarrasque Sinew').attach!)).toBe('Requires a bow.');
    expect(attachBlocker(plain('Shortbow', 'Far'), rules(items, 'Tarrasque Sinew').attach!)).toBeNull();
  });

  it('gives featureless armor the Valorstone Resilient mitigation', () => {
    const c = sheet(c => { c.activeArmor = { name: 'Leather Armor', score: 3, major: 6, severe: 13, tier: 1 }; });
    const stone = carry(c, items, 'Valorstone');
    expect(c.activeArmor!.automation).toBeUndefined();
    attachItem(c, stone, c.activeArmor!);
    expect(c.activeArmor!.feature?.name).toBe('Resilient');
    expect(c.activeArmor!.automation?.mitigation?.some(option => option.id === 'resilient')).toBe(true);
  });
});
