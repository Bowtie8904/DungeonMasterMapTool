// Task L2c: entry-level mitigation of automation v2 sources. An effect's own mitigation options (EffectDef.mitigation, with the
// options that keep the effect, preserveEffect and preserveAfterIncomingDamage), a loadout card's damage rewards
// (conditionalDamageRewards) and its unarmored base (unarmoredBase) are resolved through v1's real code with the archived v1
// entries and through the converted live entries, over randomized damage, sheets and selections: the dialog's options, the
// arithmetic, blockers, costs, the kept and ended effects, Hope, Armor Slots, derived stats and the report must match. The host
// half is MitigationRulesTest and OnlineSessionServerTest (live v2 sheets).
import { describe, expect, it } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { convertV1Automation, convertV1DmEffect } from '../automation-v2/convert-v1';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import { sheetSources } from '../automation-v2/dispatch';
import type { Automation as V2Automation, Category, Effect } from '../automation-v2/schema';
import { syncAutomationState } from './automation-state';
import { mockCharacter, type CharacterSheet, type TraitName } from './data';
import { applyDamage, availableMitigations, computeDamage, mitigationBlocker, type DamageInput, type DamageResult } from './damage';
import { addEffect, derivedStats, statBreakdown, syncResources, type Automation, type EffectDef } from './engine';

type Holder = { id?: string; name: string; automation?: Automation; features?: Holder[]; spells?: Holder[] };

function random(seed: number) {
  let state = seed >>> 0;
  return (n: number) => { state = (state * 1664525 + 1013904223) >>> 0; return state % n; };
}

/** One seeded face per die, so both resolutions roll the same faces in the same order. */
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

const entryOf = (text: string, id: string): Holder => (JSON.parse(text).entries as Holder[]).find(entry => entry.id === id)!;
const v1Entry = (category: string, id: string) => entryOf(v1CatalogText(category), id);
const liveEntry = (category: string, id: string) => entryOf(liveCatalogText(category), id);

/** Every object of `value` (depth first) that `test` accepts. */
function walk<T>(value: unknown, test: (item: Record<string, unknown>) => boolean, out: T[] = []): T[] {
  if (Array.isArray(value)) value.forEach(item => walk(item, test, out));
  else if (value && typeof value === 'object') {
    if (test(value as Record<string, unknown>)) out.push(value as T);
    Object.values(value).forEach(item => walk(item, test, out));
  }
  return out;
}

/** The newly live entries whose effects carry mitigation options, with the effects to hold beside them. */
const EFFECT_ENTRIES: Array<{ category: string; id: string; held?: string[] }> = [
  { category: 'armor', id: 'endure-all-bulwark' },
  { category: 'classes', id: 'witch-moon-foundation' },
  { category: 'classes', id: 'druid-warden-of-the-elements-mastery', held: ['Channeling: Earth'] },
  { category: 'classes', id: 'guardian' },
  { category: 'consumables', id: 'circle-of-the-void' },
  { category: 'consumables', id: 'pastries-of-warmth' },
  { category: 'consumables', id: 'vial-of-featherfall' },
  { category: 'domain-cards', id: 'book-of-yarrow' },
  { category: 'domain-cards', id: 'conjure-swarm' },
  { category: 'domain-cards', id: 'frenzy' },
  { category: 'domain-cards', id: 'specter-of-the-dark' },
  { category: 'items', id: 'soulweave-cloak' },
  { category: 'items', id: 'two-faced-aegis-brooch' },
];

interface HeldPair { entry: string; name: string; v1: EffectDef; v2: Effect; held: string[] }

/** Each effect definition with mitigation of the archived v1 entry and its converted effect in the live v2 entry. */
function heldPairs(): HeldPair[] {
  return EFFECT_ENTRIES.flatMap(({ category, id, held = [] }) => {
    const live = liveEntry(category, id);
    const v1 = walk<EffectDef>(v1Entry(category, id), item => Array.isArray(item.mitigation) && typeof item.kind === 'string');
    return v1.map(definition => {
      const v2 = walk<Effect>(live, item => item.key === definition.name && typeof item.stacking === 'string'
        && JSON.stringify(item.automation ?? {}).includes('"damage.before"'))[0];
      expect(v2, `${id}: ${definition.name}`).toBeDefined();
      return { entry: live.name, name: definition.name, v1: definition, v2, held };
    });
  });
}

/** The stored instance the host's batch builds for an applied v2 effect (AutomationBatch.apply). */
function v2Instance(effect: Effect, source: string, id: string): CharacterSheet['effects'][number] {
  const { duration, bindings: _bindings, ...definition } = structuredClone(effect);
  return { ...definition, id, until: duration, source, sourceKey: '', params: {} } as unknown as CharacterSheet['effects'][number];
}

function baseSheet(next: (n: number) => number): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.activeArmor = undefined; c.activeWeapons = [];
  c.level = 1 + next(10);
  c.proficiency.on = 1 + next(3);
  c.hp.slots = 4 + next(4); c.hp.on = next(c.hp.slots + 1);
  c.stress.slots = 6; c.stress.on = next(7);
  c.hope.slots = 6; c.hope.on = next(7);
  c.armorTrack.slots = next(7); c.armorTrack.on = next(c.armorTrack.slots + 1);
  return c;
}

function normalized(r: DamageResult, ids: string[]) {
  const at = (id: string) => ids.indexOf(id);
  return {
    input: r.input, damage: r.damage, major: r.major, severe: r.severe, incoming: r.incoming, final: r.final, negated: r.negated,
    hp: r.hp, hpBeforeReplace: r.hpBeforeReplace, armorUsed: r.armorUsed, armorMarked: r.armorMarked, costs: r.costs, error: r.error,
    applied: r.applied.map(m => at(m.id)), inactive: Object.entries(r.inactive).map(([id, why]) => [at(id), why]).sort(),
    used: Object.entries(r.used).map(([id, faces]) => [at(id), faces]).sort(),
  };
}

const state = (c: CharacterSheet) => {
  const d = derivedStats(c);
  return { hp: c.hp.on, stress: c.stress.on, hope: c.hope.on, armor: c.armorTrack.on, resources: c.resources,
    effects: c.effects.map(e => ({ name: e.name, kind: e.kind, until: e.until, text: e.text, source: e.source })),
    evasion: d.evasion, major: d.major, severe: d.severe, armorScore: d.armorSlots };
};

const listing = (c: CharacterSheet) => availableMitigations(c).map(m => [m.source, m.option.label, !!m.option.passive,
  !!m.option.defaultOn, m.option.description]);

/**
 * Resolves the same damage on a sheet holding the v1 effect and one holding its converted v2 instance, several hits in a row (so
 * kept, preserved and ended effects carry over), and compares everything the player sees and the sheet keeps.
 */
function compareHeld(pair: HeldPair, seed: number, runs: number): number {
  let applied = 0;
  for (let run = 0; run < runs; run++) {
    const sheets = [1, 2].map(version => {
      const next = random(seed * 1000 + run);
      const c = baseSheet(next);
      // A held v1 channel effect (its group gives the channel tags, task I7).
      for (const [i, name] of pair.held.entries())
        c.effects.push({ id: `held-${i}`, name, kind: 'buff', until: 'manual', modifiers: [],
          ...name.startsWith('Channeling: ') && { group: 'channel' } } as never);
      if (version === 1) addEffect(c, structuredClone(pair.v1), pair.entry);
      else c.effects.push(v2Instance(pair.v2, pair.entry, `held-v2-${run}`));
      expect(syncAutomationState(c)).toBeUndefined();
      syncResources(c);
      return c;
    });
    const [c1, c2] = sheets;
    const next = random(seed * 7919 + run);
    for (let attempt = 0; attempt < 4; attempt++) {
      const o1 = availableMitigations(c1), o2 = availableMitigations(c2);
      expect(listing(c2), `${pair.name} options`).toEqual(listing(c1));
      expect(o2.every(m => !m.v2?.problem), `${pair.name}: ${o2.map(m => m.v2?.problem).join('; ')}`).toBe(true);
      const type = next(2) ? 'magic' as const : 'physical' as const;
      const picks = o1.map(() => next(3) > 0);
      const base = { damage: next(31), type, armor: next(2) === 1, armorCount: 1 + next(4) };
      const i1: DamageInput = { ...base, selected: new Set(o1.filter((_, i) => picks[i]).map(m => m.id)), rolls: {} };
      const i2: DamageInput = { ...base, selected: new Set(o2.filter((_, i) => picks[i]).map(m => m.id)), rolls: {} };
      for (const [i, m] of o1.entries())
        expect(mitigationBlocker(c2, o2[i], type, base.damage), `${pair.name} ${m.option.id} blocker`).toBe(mitigationBlocker(c1, m, type, base.damage));
      const roll = seed * 31 + run * 7 + attempt;
      const d1 = dice(roll), d2 = dice(roll);
      const r1 = computeDamage(c1, o1, i1, d1), r2 = computeDamage(c2, o2, i2, d2);
      expect(normalized(r2, o2.map(m => m.id)), `${pair.name} run ${run}/${attempt} ${JSON.stringify(base)}`)
        .toEqual(normalized(r1, o1.map(m => m.id)));
      if (r1.error || base.damage <= 0) continue;
      const s1 = applyDamage(c1, r1, type, d1), s2 = applyDamage(c2, r2, type, d2);
      expect(s2, `${pair.name} report`).toBe(s1);
      expect(state(c2), `${pair.name} sheet`).toEqual(state(c1));
      expect(sheetSources(c2).problems, `${pair.name} sources`).toEqual([]);
      applied++;
    }
  }
  return applied;
}

describe('L2c effect mitigation: an effect\'s own options resolve like the v1 effect\'s', () => {
  const pairs = heldPairs();

  it('finds every effect with mitigation of the newly live entries in both versions', () => {
    expect(pairs.map(pair => pair.name)).toEqual(['Last Bastion', 'Night\'s Glamour', 'Elemental Dominion: Earth', 'Unstoppable',
      'Circle of the Void', 'Pastry Warmth', 'Featherfall', 'Magic Immunity', 'Tekaira Armored Beetles', 'Frenzied',
      'Specter of the Dark', 'Incorporeal (Soulweave Cloak)', 'Aegis: Physical Immunity', 'Aegis: Magic Immunity']);
  });

  it.each(heldPairs().map((pair, i) => [pair.name, pair, i] as const))('%s', (_name, pair, i) => {
    expect(compareHeld(pair, 300 + i, 25)).toBeGreaterThan(10);
  }, 120_000);

  it('converts the options that keep their effect to gates and the effect\'s ends to unlessOption', () => {
    const glamour = pairs.find(pair => pair.name === 'Night\'s Glamour')!.v2;
    expect(glamour.ends).toContainEqual({ event: 'hp.marked', when: { expr: 'event.marked.damage || event.marked.stress == 0' }, unlessOption: 'maintain' });
    const maintain = glamour.automation!.rules.find(rule => rule.id === 'mitigation-maintain')!;
    expect(maintain.presentation).toEqual({ optionId: 'maintain' });
    expect(maintain.steps).toContainEqual({ type: 'damageGate', gate: 'preserveOnHp' });
    const beetles = pairs.find(pair => pair.name === 'Tekaira Armored Beetles')!.v2;
    expect(beetles.ends).toEqual([{ event: 'damage.after', when: { expr: 'event.damage.amount > 0' }, unlessOption: 'keep' }]);
    expect(beetles.automation!.rules.find(rule => rule.id === 'mitigation-keep')!.steps).toContainEqual({ type: 'damageGate', gate: 'preserveOnDamage' });
  });

  it('keeps Night\'s Glamour when its option is applied and ends it otherwise, as v1', () => {
    const pair = pairs.find(item => item.name === 'Night\'s Glamour')!;
    for (const keep of [true, false]) {
      const results = [1, 2].map(version => {
        const c = baseSheet(random(77));
        c.hp.slots = 6; c.hp.on = 0; c.stress.slots = 6; c.stress.on = 0; c.armorTrack.slots = 0; c.armorTrack.on = 0;
        if (version === 1) addEffect(c, structuredClone(pair.v1), pair.entry);
        else c.effects.push(v2Instance(pair.v2, pair.entry, 'glamour'));
        const options = availableMitigations(c);
        const r = computeDamage(c, options, { damage: 30, type: 'physical', armor: false, selected: new Set(keep ? options.map(m => m.id) : []) }, () => 1);
        expect(applyDamage(c, r, 'physical', () => 1)).toBeTruthy();
        const held = c.effects.find(e => e.name === 'Night\'s Glamour');
        // The receipt the host's hp.marked reads when another option cleared the Stress the maintenance paid.
        return { kept: !!held, stress: c.stress.on, receipt: held?.hpMaintenance };
      });
      expect(results[1]).toEqual(results[0]);
      expect(results[0]).toEqual({ kept: keep, stress: keep ? 1 : 0, receipt: keep ? 1 : undefined });
    }
  });
});

describe('L2c conversion rules', () => {
  const fail = (value: unknown, category: Category = 'classes') => {
    try { convertV1Automation(structuredClone(value), category, '/automation'); } catch (error) {
      return (error as CatalogValidationError).diagnostics[0];
    }
    return undefined;
  };
  const effect = (extra: Record<string, unknown>, option: Record<string, unknown>) => ({ actions: [{ id: 'use', label: 'Use',
    steps: [{ op: 'effect', effect: { name: 'Ward', kind: 'buff', ...extra, mitigation: [{ id: 'keep', label: 'Keep', cost: { hope: 1 }, ...option }] } }] }] });

  it('keeps only an effect\'s own options that keep it, and only beside the end they keep it from', () => {
    expect(fail(effect({ endOnMarkedHp: true }, { preserveEffect: 'Ward' }))).toBeUndefined();
    expect(fail(effect({ endAfterIncomingDamage: true }, { preserveAfterIncomingDamage: 'Ward' }))).toBeUndefined();
    expect(fail(effect({ endOnMarkedHp: true }, { preserveEffect: 'Other' })))
      .toMatchObject({ code: 'v1-unsupported', path: '/automation/actions/0/steps/0/effect/mitigation/0/preserveEffect' });
    expect(fail(effect({}, { preserveEffect: 'Ward' })))
      .toMatchObject({ code: 'v1-ambiguous', path: '/automation/actions/0/steps/0/effect/mitigation/0/preserveEffect' });
    expect(fail(effect({ endOnMarkedHp: true }, { preserveAfterIncomingDamage: 'Ward' }))).toMatchObject({ code: 'v1-ambiguous' });
    // Only an effect's option can keep an effect.
    expect(fail({ mitigation: [{ id: 'a', label: 'A', reduce: 1, preserveEffect: 'Ward' }] })).toMatchObject({ code: 'v1-unsupported' });
  });

  it('reads the unarmored base and damage rewards from domain cards only', () => {
    const base = { unarmoredBase: { score: 3, trait: 'Strength', thresholdsByTier: { 1: [9, 19] } } };
    expect(fail(base, 'domain-cards')).toBeUndefined();
    expect(fail(base, 'classes')).toMatchObject({ code: 'v1-ambiguous', path: '/automation/unarmoredBase' });
    const rewards = { conditionalDamageRewards: [{ minHp: 1, gainHope: 1 }] };
    expect(fail(rewards, 'domain-cards')).toBeUndefined();
    expect(fail(rewards, 'items')).toMatchObject({ code: 'v1-ambiguous', path: '/automation/conditionalDamageRewards' });
    expect(fail({ conditionalDamageRewards: [{ minHp: 1 }] }, 'domain-cards')).toMatchObject({ code: 'v1-ambiguous' });
  });

  it('converts a DM effect\'s mitigation preset to its own damage.before rule since L3, as the host does (DmCustomEffects.toV2)', () => {
    expect(convertV1DmEffect({ id: 'dm-1', name: 'Shielded', kind: 'buff', dmManaged: true,
      mitigation: [{ id: 'm', label: 'Shield', passive: true, reduce: 1 }] }).automation!.rules).toEqual([{ id: 'mitigation-m', label: 'Shield',
      trigger: { type: 'event', event: 'damage.before', activation: 'automatic' }, steps: [{ type: 'adjustDamage', operation: 'reduce', amount: 1 }] }]);
  });

  it('ships the newly converting entries as v2 and keeps Stance Fighter on v1 with its named blocker', () => {
    for (const { category, id } of [...EFFECT_ENTRIES, { category: 'domain-cards', id: 'bare-bones' },
      { category: 'domain-cards', id: 'blood-touched' }, { category: 'domain-cards', id: 'valor-touched' }]) {
      const text = JSON.stringify(liveEntry(category, id));
      expect(text.includes('"rules"'), id).toBe(true);
      for (const field of ['"mitigation"', '"conditionalDamageRewards"', '"unarmoredBase":{', '"preserveEffect"'])
        expect(text.includes(field), `${id} ${field}`).toBe(false);
    }
    expect(JSON.stringify(liveEntry('classes', 'brawler-martial-artist-foundation'))).toContain('"stances"');
  });
});

const card = (name: string, domain: string, automation?: unknown) =>
  ({ level: 1, domain, type: 'Ability', name, text: '', recall: 0, ...automation !== undefined && { automation } }) as never;

describe('L2c damage rewards: Blood-Touched and Valor-Touched resolve like v1', () => {
  it.each([['blood-touched', 'Blood'], ['valor-touched', 'Valor']] as const)('%s', (id, domain) => {
    const v1 = v1Entry('domain-cards', id), live = liveEntry('domain-cards', id);
    expect(JSON.stringify(live.automation)).toContain('"damage.after"');
    let rewarded = 0;
    for (let run = 0; run < 400; run++) {
      const sheets = [v1.automation, live.automation].map(automation => {
        const next = random(9000 + run);
        const c = baseSheet(next);
        c.loadout.push(card(live.name, domain, structuredClone(automation)));
        // Other cards of the domain count toward the reward's loadout gate (4 or more).
        for (let i = next(6); i > 0; i--) c.loadout.push(card(`${domain} card ${i}`, domain));
        // An Armor Slot cost marks Armor too (v1 `noArmorMarked` reads it), and Overflowing armor gains Hope on an over-clear.
        c.features.push({ source: 'test', name: 'Plating', text: '', automation: { mitigation: [{ id: 'plate', label: 'Plate', cost: { armor: 1 }, reduce: 2 }] } });
        if (next(2)) c.activeArmor = { name: 'Reservoir', score: 3, major: 6, severe: 12, tier: 1, automation: { overflowHope: 1 } } as never;
        expect(syncAutomationState(c)).toBeUndefined();
        syncResources(c);
        return c;
      });
      const [c1, c2] = sheets;
      const next = random(4242 + run);
      const type = next(2) ? 'magic' as const : 'physical' as const;
      const plate = next(2) === 1;
      const base = { damage: 1 + next(30), type, armor: next(2) === 1, armorCount: 1 };
      const outcome = (c: CharacterSheet) => {
        const options = availableMitigations(c);
        const r = computeDamage(c, options, { ...base, selected: new Set(plate ? options.map(m => m.id) : []), rolls: {} }, () => 1);
        return { r, report: r.error ? r.error : applyDamage(c, r, type, () => 1) };
      };
      const o1 = outcome(c1), o2 = outcome(c2);
      expect(o2.report, `${id} run ${run}`).toBe(o1.report);
      expect(state(c2), `${id} run ${run}`).toEqual(state(c1));
      if (typeof o1.report === 'string' && o1.report.includes(`${live.name}:`)) rewarded++;
    }
    expect(rewarded).toBeGreaterThan(10);
  });

  it('names a damage rule it cannot apply instead of dropping it, and applies nothing of it', () => {
    const live = structuredClone(liveEntry('domain-cards', 'blood-touched').automation) as unknown as V2Automation;
    const rule = live.rules.find(item => item.id === 'damage-reward-1')!;
    rule.steps.push({ type: 'report', text: '{x}', values: { x: { expr: 'actor.level / (actor.level - actor.level)' } } });
    const c = baseSheet(random(5));
    c.hp.on = 0; c.hp.slots = 6; c.hope.on = 0;
    c.loadout.push(card('Blood-Touched', 'Blood', live));
    for (let i = 1; i <= 3; i++) c.loadout.push(card(`Blood card ${i}`, 'Blood'));
    expect(syncAutomationState(c)).toBeUndefined();
    const r = computeDamage(c, availableMitigations(c), { damage: 30, type: 'physical', armor: false, selected: new Set() }, () => 1);
    const report = applyDamage(c, r, 'physical', () => 1)!;
    expect(report).toMatch(/Blood-Touched: damage-reward-1 was not applied \(.*zero/i);
    expect(c.hope.on).toBe(0);
  });
});

describe('L2c unarmored base: Bare Bones derives like v1', () => {
  it('derives the Armor Score, thresholds and their breakdown like v1 with and without armor', () => {
    const v1 = v1Entry('domain-cards', 'bare-bones'), live = liveEntry('domain-cards', 'bare-bones');
    for (let run = 0; run < 80; run++) {
      const sheets = [v1.automation, live.automation].map(automation => {
        const next = random(600 + run);
        const c = baseSheet(next);
        c.traits = c.traits.map(trait => ({ ...trait, mod: next(5) - 1 }));
        c.loadout.push(card('Bare Bones', 'Valor', structuredClone(automation)));
        if (next(3) === 0) c.activeArmor = { name: 'Chainmail', score: 4, major: 7, severe: 15, tier: 1 } as never;
        if (next(2)) c.loadout.push(card('Sturdy', 'Valor', { modifiers: [{ stat: 'armorScore', value: 1 }, { stat: 'thresholds', value: 2 }] }));
        if (next(2)) c.effects.push({ id: 'str', name: 'Strong', kind: 'buff', until: 'manual', modifiers: [{ stat: 'trait.Strength' as TraitName, value: 1 }] } as never);
        expect(syncAutomationState(c)).toBeUndefined();
        return c;
      });
      const [c1, c2] = sheets;
      expect(derivedStats(c2), `run ${run}`).toEqual(derivedStats(c1));
      expect(statBreakdown(c2), `run ${run}`).toEqual(statBreakdown(c1));
    }
  });
});
