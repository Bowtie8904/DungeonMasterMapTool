// The remaining mitigation option fields of automation v2 sources (report, reportRoll, hiddenRoll, destroyResourceOnMax, giveFear,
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

/** A mitigation source: its v2 automation and the IDs of the pools it declares (they hold a random amount before the damage). */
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
  'Resonant Aegis': '80ede670c67f30ec9f3118636ab75739a23774ea', 'Prismhide Armor': '0e88f36b27fc514747a0e43d7ee5c5e9cdb7fcf5',
  'Briarforged Armor': '311998c420f83ca8d0bbd9d194403b32d86dcbf8', 'Ruinwake Aegis': 'caefaeef9b35277330b77e010256e19160ee92f0',
  'Brightnerv Vest': '2345a880f668508ef28850067b7e1149a80d4728', 'Gravefaith Harness': 'ed1686d8cd4883aabe3d53a28863aa31bd332b7c',
  'Banded Armor': '555312c419785e7d0baf7f1a54c7b5519cbcdaed', 'Improved Banded Armor': '9dcd651cf55b1caa661a691bffb20b019864a898',
  'Advanced Banded Armor': '10399167463699014aafafa6e87676d0787c6553', 'Legendary Banded Armor': '3a904730ccb884aa94a3fc67f0e60784c7002ffa',
  'Godbound Laminar': '3c9ffc017f9f8a98eae9c0ecc80b53b2341929b6', 'Knightly Bulwark': '8f40505a3ca5193b9c05637a81f514a52fce7b37',
  'Not Done Yet': 'a14f1ce63d3f7d5e5cbdaa9553f9c2e7b4a7197b', 'Eye for an Eye': '64456b18565dc194cea17ecb1b32c2d6730c52e2',
  'Deadly Vengeance': 'b3f7cf64ec030577b934ca1f71d58e50bf0084a3', 'Mirror of Marigold': 'efb6d8f01282df926026c46602959a098a0275aa',
  'Dark Army': 'ad1fe0c4f6054aae05e133661c90ce5698eef3f2', 'Never Upstaged': '7a663f7d6f00e354ae996d9e883cc3c19a1abb1f',
  'Octarine Brace': '067d1993346b80955e82258c394f39874d6cc93e', 'Rise Up': '27df7a687d4091d3d33d26058e6596da193f4ee6',
  'Spellcharge': '390151f5846954b4a01b500118973e0783a342ed', 'Splendor-Touched': '2be395092e3b8439ae881d4118a41da97278e9e5',
  'Thorn Skin': 'e05b4176d62956800d5dab6ba6c54b7a4b271e5b', 'Unyielding Armor': 'a6216ea8202a6d53ab74a4111154325a9e7f60d7',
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
    expect([fields.digest, armor.digest, item.digest]).toEqual(['70a30a798d15d30d852500c7e2498fe24fab4cee',
      'cb6fa776baa56e563c5a3678a5caea82c1817743', '76f8713246223a9624dd9ac5ce2c36b1118a8e61']);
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
