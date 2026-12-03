// Task L2b: the remaining MitigationOption fields of automation v2 sources (report, reportRoll, hiddenRoll, destroyResourceOnMax,
// giveFear, clearStress, gainTokens, gainHope, markStress, loadoutDomain, patronDice, reflectHp, recoveryChoice, consumeItem and
// quantity). Every converting field and every catalog option that converts with them is resolved through its converted
// `damage.before` rule over randomized damage, sheets, pools, quantities, recovery choices, dice and selections. v1's mitigation
// code is retired (task M2): what v1 resolved (the arithmetic, the dice the dialog rolls and shows, blockers, costs, the applied
// pools, Hope, Stress and items, and the report) is pinned as a digest of that trace, recorded from the v1 option on the last v1
// engine (it equalled the converted rule's trace there). The host half is MitigationRulesTest and OnlineSessionServerTest (the
// options the host settles itself).
import { describe, expect, it } from 'vitest';
import { createHash } from 'node:crypto';
import { v1CatalogText } from '../catalog-fixtures';
import { convertV1Automation } from '../automation-v2/convert-v1';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import type { Automation as V2Automation, Category } from '../automation-v2/schema';
import { syncAutomationState } from './automation-state';
import { mockCharacter, type CharacterSheet } from './data';
import { applyDamage, availableMitigations, computeDamage, mitigationBlocker, type DamageInput, type DamageResult } from './damage';
import { derivedStats, syncResources } from './engine';
import { sheetSources } from '../automation-v2/dispatch';
import type { Automation } from '../automation-v2/v1-types';

const convert = (automation: unknown, category: Category = 'classes') =>
  convertV1Automation(structuredClone(automation), category, '/automation') as unknown as V2Automation;

/** Every converting L2b field, in combinations v1 resolves in different stages. */
const FIELDS: Automation = {
  resources: [{ id: 'tokens', label: 'Charge tokens', initial: 0, max: 6 }, { id: 'plain', label: 'Plain', initial: 0 },
    { id: 'ward', label: 'Ward power', initial: 1 }],
  mitigation: [
    { id: 'report', label: 'Echo {x}', when: { armor: true }, report: 'the attacker marks a {Stress}.' },
    { id: 'hope', label: 'Divine', passive: true, when: { armor: true }, gainHope: 2 },
    { id: 'fear', label: 'Flicker', when: { armor: true, avoidsAll: true }, gainHope: 1, giveFear: 1 },
    { id: 'bulky', label: 'Bulky', passive: true, finalSevere: true, markStress: 2 },
    { id: 'rise', label: 'Rise', passive: true, when: { markingHp: true }, clearStress: 2 },
    { id: 'charge', label: 'Charge', passive: true, when: { type: 'magic', markingHp: true }, gainTokens: { resource: 'tokens', perHp: 2 } },
    { id: 'plain', label: 'Plain', defaultOn: true, markedHpOnly: true, cost: { stress: 1 }, gainTokens: { resource: 'plain', amount: 3 } },
    { id: 'recover', label: 'Recover', passive: true, when: { severity: ['severe', 'massive'] }, finalSevere: true, recoveryChoice: true },
    { id: 'retaliate', label: 'Retaliate', when: { markingHp: true }, cost: { stress: 1 }, reflectHp: true },
    { id: 'vengeance', label: 'Vengeance', when: { markingHp: true }, cost: { hope: 1 }, patronDice: 'vengeance' },
    { id: 'swarm', label: 'Swarm', quantity: true, roll: { count: 'quantity', sides: 8 }, cost: { plain: 1 } },
    { id: 'scale', label: 'Scale', quantity: true, reduce: 2, cost: { stress: 1 } },
    { id: 'severe', label: 'Severe scale', quantity: true, severity: 1, when: { armor: true }, cost: { hope: 1 } },
    { id: 'ward', label: 'Ward', cost: { hope: 1 }, roll: { sides: 8 }, destroyResourceOnMax: 'ward', reportRoll: true },
    { id: 'domain', label: 'Domain', loadoutDomain: { domain: 'Splendor', min: 2 }, replaceHp: true, cost: { stress: '@hp' } },
    { id: 'hidden', label: 'Hidden', hiddenRoll: true, defaultOn: true, when: { armor: true },
      roll: { count: '@proficiency', sides: 6, success: 6 }, saveArmor: 1 },
    { id: 'zeroes', label: 'Zeroes', passive: true, gainHope: 0, clearStress: 0, giveFear: 0, markStress: 0, report: '' },
  ],
};

/** An item option that consumes the item. */
const ITEM: Automation = { mitigation: [
  { id: 'mirror', label: 'Mirror', negate: true, cost: { hope: 1 }, consumeItem: true },
  { id: 'plain', label: 'Plain', passive: true, reduce: 1 },
] };

function random(seed: number) {
  let state = seed >>> 0;
  return (n: number) => { state = (state * 1664525 + 1013904223) >>> 0; return state % n; };
}

/** Dice for both resolutions: one seeded face per die, so both consume the sequence in the same order. */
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

function sheet(name: string, automation: unknown, next: (n: number) => number, slot: Slot, pools: readonly { id: string }[] = (automation as Automation).resources ?? []): CharacterSheet {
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
  // The pools the automation declares hold a random amount (a pool above its maximum is allowed, as v1 reads it).
  for (const resource of pools) c.resources![resource.id] = next(8);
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

/** What the dialog and the host read of the option, whichever version it comes from. */
const flags = (m: ReturnType<typeof availableMitigations>[number]) => [m.option.label, !!m.option.passive, !!m.option.defaultOn,
  !!m.option.hiddenRoll, !!m.option.reportRoll, m.option.giveFear ?? 0, !!m.option.quantity, !!m.option.recoveryChoice, m.option.markStress ?? 0,
  m.option.consumeItem ?? false];

/** A digest of everything a resolution showed and applied, comparable with the trace v1 recorded. */
const digest = (trace: unknown[]) => createHash('sha1').update(JSON.stringify(trace)).digest('hex');

/** Resolves the converted options over randomized sheets and damage; returns the applied count and the trace's digest. */
function resolve(name: string, v1: Automation, category: Category, seed: number, runs: number): { applied: number; digest: string } {
  const v2 = convert(v1, category);
  const slot = SLOTS[category];
  const trace: unknown[] = [];
  let applied = 0;
  for (let run = 0; run < runs; run++) {
    const c = sheet(name, v2, random(seed * 1000 + run), slot, v1.resources ?? []);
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

/** The trace digests of the catalog options, recorded from their v1 options on the last v1 engine (task TX0b re-pinned Never
 * Upstaged and the fields digest after a wording-only change: "gained 1 <pool> token."). */
const V1_CATALOG_DIGESTS: Record<string, string> = {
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

type Holder = { id?: string; name: string; automation?: Automation; features?: Holder[] };
const L2B = ['report', 'reportRoll', 'hiddenRoll', 'destroyResourceOnMax', 'giveFear', 'clearStress', 'gainTokens', 'gainHope', 'markStress',
  'loadoutDomain', 'patronDice', 'reflectHp', 'recoveryChoice', 'consumeItem', 'quantity'];

/** Catalog sources with an L2b field whose v1 mitigation converts. */
function catalogSources(): { name: string; category: Category; automation: Automation }[] {
  const out: { name: string; category: Category; automation: Automation }[] = [];
  for (const category of ['ancestries', 'armor', 'classes', 'communities', 'consumables', 'domain-cards', 'items', 'transformations', 'weapons'] as Category[])
    for (const entry of JSON.parse(v1CatalogText(category)).entries as Holder[])
      for (const { name, automation } of [entry, ...entry.features ?? []]) {
        const options = [...automation?.mitigation ?? [], ...automation?.conditionalMitigation ?? []];
        if (!options.some(option => L2B.some(field => Object.hasOwn(option, field)))) continue;
        try { convert(automation, category); } catch (error) {
          if (error instanceof CatalogValidationError) continue;
          throw error;
        }
        out.push({ name, category, automation: automation! });
      }
  return out;
}

describe('L2b mitigation: the remaining options resolve like their v1 options', () => {
  it('converts each field into a dialog control, declaration or consequence step in v1\'s order', () => {
    const rules = convert(FIELDS).rules;
    const rule = (id: string) => rules.find(item => item.id === `mitigation-${id}`)!;
    expect(rule('swarm').steps[0]).toEqual({ type: 'requestAmount', prompt: 'How many to spend', min: 1, max: 20, as: 'quantity', inline: true, costSuffix: ' each' });
    expect(rule('swarm').steps).toContainEqual({ type: 'damageDice', dice: { count: { expr: 'results.quantity' }, sides: 8 } });
    expect(rule('recover').steps[0]).toMatchObject({ type: 'choose', as: 'recovery', min: 1, max: 1, options: [{ id: 'hope' }, { id: 'stress' }] });
    expect(rule('domain').steps[0]).toEqual({ type: 'require', when: { expr: 'loadoutCount("Splendor") >= 2' },
      unavailable: 'Requires more matching domain cards in the active loadout' });
    expect(rule('rise').steps).toContainEqual({ type: 'damageGate', gate: 'marksHp' });
    expect(rule('rise').steps.at(-2)).toMatchObject({ type: 'change', resource: { track: 'stress' }, operation: 'clear', amount: 2 });
    expect(rule('bulky').steps).toContainEqual({ type: 'adjustDamage', operation: 'markStress', amount: 2 });
    expect(rule('fear').steps).toContainEqual({ type: 'changeFear', operation: 'gain', amount: 1 });
    expect(rule('hidden').steps).toContainEqual({ type: 'damageDice', dice: { count: { expr: 'actor.base.proficiency' }, sides: 6 }, success: 6, hidden: true });
    expect(rule('ward').steps).toContainEqual(expect.objectContaining({ type: 'damageDice', post: true, as: 'dice' }));
    expect(rule('report').steps.at(-1)).toEqual({ type: 'report', text: 'Echo {{x}}: the attacker marks a {{Stress}}.' });
    // 0 amounts and an empty report are no-ops in v1, so they leave nothing behind.
    expect(rule('zeroes').steps).toEqual([]);
    expect(convert(ITEM, 'items').rules.find(item => item.id === 'mitigation-mirror')!.steps[0]).toEqual({ type: 'consumeItem', amount: 1 });
  });

  it('rejects what v1 resolves differently or a v2 source cannot carry yet', () => {
    const fail = (mitigation: Record<string, unknown>, resources: unknown[] = []) => {
      try { convert({ resources, mitigation: [{ id: 'a', label: 'A', ...mitigation }] }); } catch (error) { return (error as CatalogValidationError).diagnostics[0]; }
      return undefined;
    };
    expect(fail({ protectionZone: true })).toMatchObject({ code: 'v1-unsupported', path: '/automation/mitigation/0/protectionZone' });
    expect(fail({ gainHope: -1 })).toMatchObject({ code: 'v1-bounds', path: '/automation/mitigation/0/gainHope' });
    expect(fail({ clearStress: 1.5 })).toMatchObject({ code: 'v1-bounds' });
    expect(fail({ giveFear: -1 })).toMatchObject({ code: 'v1-bounds' });
    expect(fail({ gainTokens: { resource: 'other', amount: 1 } })).toMatchObject({ code: 'v1-unsupported', path: '/automation/mitigation/0/gainTokens/resource' });
    expect(fail({ gainTokens: { resource: 'pool', amount: -1 } }, [{ id: 'pool', label: 'Pool', initial: 0 }])).toMatchObject({ code: 'v1-bounds' });
    expect(fail({ hiddenRoll: true })).toMatchObject({ code: 'v1-unsupported', path: '/automation/mitigation/0/hiddenRoll' });
    expect(fail({ hiddenRoll: true, roll: { sides: 8 } })).toMatchObject({ code: 'v1-unsupported' });
    expect(fail({ reportRoll: true })).toMatchObject({ code: 'v1-unsupported', path: '/automation/mitigation/0/reportRoll' });
    expect(fail({ patronDice: 'heal' })).toMatchObject({ code: 'v1-shape' });
    // A consumed item needs an inventory source (v1 never offers the option of another source), so the entry stays v1.
    expect(fail({ consumeItem: true })).toMatchObject({ code: 'v1-unsupported', path: '/automation/mitigation/0/consumeItem' });
  });

  it('resolves every converting field exactly like v1 over randomized damage, sheets, pools and selections', () => {
    const fields = resolve('Ward', FIELDS, 'classes', 1, 120), armor = resolve('Ward', FIELDS, 'armor', 3, 30), item = resolve('Item', ITEM, 'items', 2, 60);
    expect(fields.applied).toBeGreaterThan(50);
    expect(armor.applied).toBeGreaterThan(10);
    expect(item.applied).toBeGreaterThan(30);
    // Recorded from the v1 options on the last v1 engine.
    expect([fields.digest, armor.digest, item.digest]).toEqual(['70a30a798d15d30d852500c7e2498fe24fab4cee',
      'cb6fa776baa56e563c5a3678a5caea82c1817743', '76f8713246223a9624dd9ac5ce2c36b1118a8e61']);
  }, 240_000);

  it('resolves every converting catalog option exactly like v1', () => {
    const sources = catalogSources();
    expect(sources.length).toBeGreaterThanOrEqual(24);
    const slots = new Set<Slot>();
    const digests = sources.map(({ name, automation, category }, i) => {
      slots.add(SLOTS[category]);
      return [name, resolve(name, automation, category, 100 + i, 40).digest];
    });
    expect([...slots].sort()).toEqual(['armor', 'card', 'feature', 'item']);
    expect(Object.fromEntries(digests)).toEqual(V1_CATALOG_DIGESTS);
  }, 240_000);

  it('shows the declared quantity and recovery controls and asks the host for the hidden roll as v1 does', () => {
    const c = sheet('Ward', convert(FIELDS), random(5), 'feature');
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
