// The remaining mitigation option fields of automation sources (report, reportRoll, hiddenRoll, destroyResourceOnMax, giveFear,
// clearStress, gainTokens, gainHope, markStress, loadoutDomain, patronDice, reflectHp, recoveryChoice, consumeItem and quantity).
// The option fields (FIXTURES.fields, FIXTURES.item) and the catalog sources that use them (FIXTURES.catalog) are resolved through
// their `damage.before` rules over randomized damage, sheets, pools, quantities, recovery choices, dice and selections; the
// arithmetic, the dice the dialog rolls and shows, blockers, costs, the applied pools, Hope, Stress and items, and the report are
// pinned as a digest of that trace. The host half is MitigationRulesTest and OnlineSessionServerTest (the options the host settles
// itself).
import { describe, expect, it } from 'vitest';
import { createHash } from 'node:crypto';
import type { Automation, Category } from '../automation/schema';
import { syncAutomationState } from './automation-state';
import { mockCharacter, type CharacterSheet } from './data';
import { applyDamage, availableMitigations, computeDamage, mitigationBlocker, type DamageInput, type DamageResult } from './damage';
import { derivedStats, syncResources } from './engine';
import { sheetSources } from './automation/dispatch';

import FIXTURES from '../test-support/fixtures/daggerheart/mitigation-option-fields.json';

/** A mitigation source: its automation and the IDs of the pools it declares (they hold a random amount before the damage). */
type Source = { automation: unknown; pools: string[] };

/**
 * Every option field, in combinations resolved in different stages (FIXTURES.fields; on armor too, FIXTURES.fieldsOnArmor), and an
 * item option that consumes the item beside a plain one (FIXTURES.item).
 */
const FIELDS = FIXTURES.fields as Source;

function random(seed: number) {
  let state = seed >>> 0;
  return (n: number) => { state = (state * 1664525 + 1013904223) >>> 0; return state % n; };
}

/** Seeded dice: one face per die, consumed in a fixed order. */
function dice(seed: number) {
  const next = random(seed);
  return (expr: string) => {
    const match = /^(\d*)d(\d+)([+-]\d+)?$/.exec(expr.trim());
    if (!match) throw new Error(`Unexpected dice ${expr}`);
    let total = Number(match[3] ?? 0);
    for (let i = 0; i < Number(match[1] || 1); i++) total += 1 + next(Number(match[2]));
    return total;
  };
}

type Slot = 'feature' | 'heritage' | 'armor' | 'weapon' | 'card' | 'item';
const SLOTS: Record<Category, Slot> = { ancestries: 'heritage', communities: 'heritage', classes: 'feature', transformations: 'feature',
  armor: 'armor', weapons: 'weapon', 'domain-cards': 'card', items: 'item', consumables: 'item' };

function mount(c: CharacterSheet, slot: Slot, name: string, automation: Automation): void {
  switch (slot) {
    case 'feature': c.features.push({ source: 'test', name, text: '', automation }); break;
    case 'heritage': c.heritage.push({ source: 'test', name, text: '', automation }); break;
    case 'armor': c.activeArmor = { name, score: 3, major: 5, severe: 11, tier: 1, automation } as never; break;
    case 'weapon': c.activeWeapons = [{ name, slot: 'Primary', damageType: 'phys', trait: 'Agility', range: 'Far', damage: 'd6', hands: 2, tier: 1,
      automation } as never]; break;
    case 'card': c.loadout.push({ level: 1, domain: 'Splendor', type: 'Ability', name, text: '', recall: 0, automation } as never); break;
    case 'item': c.inventory.push({ name, type: 'gear', qty: 1 + 0, automation } as never); break;
  }
}

function sheet(name: string, automation: unknown, next: (n: number) => number, slot: Slot, pools: readonly string[] = []): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.activeArmor = undefined; c.activeWeapons = [];
  c.level = 1 + next(10);
  c.proficiency.on = 1 + next(3);
  c.hp.slots = 4 + next(4); c.hp.on = next(c.hp.slots + 1);
  c.stress.slots = 6; c.stress.on = next(7);
  c.hope.slots = 6; c.hope.on = next(7);
  c.armorTrack.slots = next(7); c.armorTrack.on = next(c.armorTrack.slots + 1);
  for (let i = next(3); i > 0; i--) c.loadout.push({ level: 1, domain: next(2) ? 'Splendor' : 'Blade', type: 'Ability', name: `Filler ${i}`, text: '', recall: 0 } as never);
  mount(c, slot, name, structuredClone(automation) as Automation);
  if (slot === 'item') c.inventory[0].qty = 1 + next(3);
  expect(syncAutomationState(c)).toBeUndefined();
  syncResources(c);
  // The pools the automation declares hold a random amount (a pool above its maximum is allowed).
  for (const id of pools) c.resources![id] = next(8);
  return c;
}

function normalized(r: DamageResult, ids: string[]) {
  const at = (id: string) => ids.indexOf(id);
  return {
    input: r.input, damage: r.damage, major: r.major, severe: r.severe, incoming: r.incoming, final: r.final, negated: r.negated,
    hp: r.hp, hpBeforeReplace: r.hpBeforeReplace, armorUsed: r.armorUsed, armorMarked: r.armorMarked, costs: r.costs, error: r.error,
    recovery: r.recovery, quantities: Object.entries(r.quantities).map(([id, n]) => [at(id), n]).sort(),
    applied: r.applied.map(m => at(m.id)), inactive: Object.entries(r.inactive).map(([id, why]) => [at(id), why]).sort(),
    used: Object.entries(r.used).map(([id, faces]) => [at(id), faces]).sort(),
  };
}

const state = (c: CharacterSheet) => {
  const d = derivedStats(c);
  return { hp: c.hp.on, stress: c.stress.on, hope: c.hope.on, armor: c.armorTrack.on, resources: c.resources,
    items: c.inventory.map(item => item.qty), evasion: d.evasion, major: d.major, severe: d.severe };
};

/** What the dialog and the host read of the option. */
const flags = (m: ReturnType<typeof availableMitigations>[number]) => [m.option.label, !!m.option.passive, !!m.option.defaultOn,
  !!m.option.hiddenRoll, !!m.option.reportRoll, m.option.giveFear ?? 0, !!m.option.quantity, !!m.option.recoveryChoice, m.option.markStress ?? 0,
  m.option.consumeItem ?? false];

/** A digest of everything a resolution showed and applied. */
const digest = (trace: unknown[]) => createHash('sha1').update(JSON.stringify(trace)).digest('hex');

/** Resolves the options over randomized sheets and damage; returns the applied count and the trace's digest. */
function resolve(name: string, source: Source, category: Category, seed: number, runs: number): { applied: number; digest: string } {
  const v2 = source.automation;
  const slot = SLOTS[category];
  const trace: unknown[] = [];
  let applied = 0;
  for (let run = 0; run < runs; run++) {
    const c = sheet(name, v2, random(seed * 1000 + run), slot, source.pools);
    const options = availableMitigations(c);
    expect(options.every(m => !m.v2?.problem), `${name}: ${options.map(m => m.v2?.problem).join('; ')}`).toBe(true);
    trace.push(options.map(flags));
    const next = random(seed * 7919 + run);
    for (let attempt = 0; attempt < 3; attempt++) {
      const type = next(2) ? 'magic' as const : 'physical' as const;
      const picks = options.map(() => next(2) === 0);
      const quantities = options.map(() => 1 + next(3));
      const recovery = [undefined, 'hope', 'stress'][next(3)];
      const base = { damage: next(31), type, armor: next(2) === 1, armorCount: 1 + next(4), ...recovery && { recovery } };
      const input: DamageInput = { ...base, selected: new Set(options.filter((_, i) => picks[i]).map(m => m.id)), rolls: {},
        quantities: Object.fromEntries(options.map((m, i) => [m.id, quantities[i]])) };
      trace.push(options.map(m => mitigationBlocker(c, m, type, base.damage)));
      const d = dice(seed * 31 + run * 7 + attempt);
      const r = computeDamage(c, options, input, d);
      trace.push(normalized(r, options.map(m => m.id)));
      if (r.error || base.damage <= 0) continue;
      trace.push(applyDamage(c, r, type, d), state(c));
      expect(sheetSources(c).problems, `${name} sources`).toEqual([]);
      applied++;
      // A spent item or changed pool changes what the next resolution offers.
      trace.push(availableMitigations(c).map(m => [m.option.label, mitigationBlocker(c, m, type, base.damage)]));
    }
  }
  return { applied, digest: digest(trace) };
}

/** The trace digests of the catalog options. */
const CATALOG_DIGESTS: Record<string, string> = {
  'Resonant Aegis': '1c74dbf72445e204348af6574c2d4a8b66e06792', 'Prismhide Armor': 'b7a0725d56286ae21430a42b665bbb622339242d',
  'Briarforged Armor': '2f7101e7e35b227a95217222d8db13944aa1cda6', 'Ruinwake Aegis': 'cf792d632e0d0650f57ab18f1f6f06d252af261e',
  'Brightnerv Vest': '6591ebb70510244d1f4aba534968673f297ba058', 'Gravefaith Harness': '0120a0882aee311361ea92fee74cc22ea6d2aa3c',
  'Banded Armor': 'ce74836b1998b7406635e2275e54ddce3e37882e', 'Improved Banded Armor': '6b6036d1b512ed0df9de9ca591a7e00679d5a119',
  'Advanced Banded Armor': '6c73f82efce4fdbd728f4391908b6d3fe5192334', 'Legendary Banded Armor': '6564afdfaac4dced970b204d090f6add09c3f4f8',
  'Godbound Laminar': 'c4ae5e55b5e46dd1f9c0c0083bcd441aab30d3bf', 'Knightly Bulwark': 'fc35732ce4ee01791d6562ee7dae07995439d31d',
  'Not Done Yet': '2ca426a819116e8c7214c0a57d93310a4ad8c965', 'Eye for an Eye': '04657c8d4960350df7273e8eabf3d2b7bd662f73',
  'Deadly Vengeance': 'bdf4e3eb5dac6f5a5d25904e0ef7db19115118da', 'Mirror of Marigold': '4081c4fa30cf47377bce847278d435edef800d49',
  'Dark Army': '756a944b9cad8a25003b861dc2fde3d478ddd5b7', 'Never Upstaged': 'd569da0a29dbe04d2c05be47767e484ce65f0623',
  'Octarine Brace': 'f535ecc20b150a5ed6fe20219318a89e734f34ca', 'Rise Up': '7c6b99bd1605b9bbc11155840c945f59a9d1c74c',
  'Spellcharge': 'e48f28a701e9762910b66a180427674284982f98', 'Splendor-Touched': 'b15a4e13938ff3096019c704fb516ceef63bdc4c',
  'Thorn Skin': '4683da23bbd032bdf1f0eaf4568769a431732801', 'Unyielding Armor': '26d8b11ecee271c13165abaa71a1d5c26c945236',
};

/** Catalog sources with one of these option fields. */
const catalogSources = () => FIXTURES.catalog as Array<Source & { name: string; category: Category }>;

describe('the remaining mitigation options', () => {
  it('resolves every option field over randomized damage, sheets, pools and selections', () => {
    const fields = resolve('Ward', FIELDS, 'classes', 1, 120), armor = resolve('Ward', FIXTURES.fieldsOnArmor, 'armor', 3, 30);
    const item = resolve('Item', FIXTURES.item, 'items', 2, 60);
    expect(fields.applied).toBeGreaterThan(50);
    expect(armor.applied).toBeGreaterThan(10);
    expect(item.applied).toBeGreaterThan(30);
    expect([fields.digest, armor.digest, item.digest]).toEqual(['04a62ae2b9b4b01b60dcb9d24a326dfd60957ce8',
      'c172d486ecb2a1332d7f8fa770ba87e3481d0935', '68508d114ebdbda976c0d1ff5610c5fd573bd0f2']);
  }, 240_000);

  it('resolves every catalog option with these fields', () => {
    const sources = catalogSources();
    expect(sources.length).toBeGreaterThanOrEqual(24);
    const slots = new Set<Slot>();
    const digests = sources.map((source, i) => {
      slots.add(SLOTS[source.category]);
      return [source.name, resolve(source.name, source, source.category, 100 + i, 40).digest];
    });
    expect([...slots].sort()).toEqual(['armor', 'card', 'feature', 'item']);
    expect(Object.fromEntries(digests)).toEqual(CATALOG_DIGESTS);
  }, 240_000);

  it('shows the declared quantity and recovery controls and asks the host for the hidden roll', () => {
    const c = sheet('Ward', structuredClone(FIELDS.automation), random(5), 'feature');
    const options = availableMitigations(c);
    const swarm = options.find(m => m.option.id === 'mitigation-swarm')!;
    expect(swarm.option).toMatchObject({ quantity: true, quantityLimit: 20, quantityPrompt: 'How many to spend', quantityCostSuffix: ' each' });
    expect(options.find(m => m.option.id === 'mitigation-recover')!.option.choice).toMatchObject({
      prompt: 'Not Done Yet (automatic on Severe damage)', ariaLabel: 'Not Done Yet recovery',
      options: [{ id: 'hope', label: 'Gain 1 Hope' }, { id: 'stress', label: 'Clear 1 Stress' }] });
    expect(options.find(m => m.option.id === 'mitigation-hidden')!.option.hiddenRoll).toBe(true);
    expect(options.find(m => m.option.id === 'mitigation-fear')!.option.giveFear).toBe(1);
  });
});
