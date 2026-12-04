// Task L2c: entry-level mitigation of automation v2 sources. An effect's own mitigation options (EffectDef.mitigation, with the
// options that keep the effect, preserveEffect and preserveAfterIncomingDamage), a loadout card's damage rewards
// (conditionalDamageRewards) and its unarmored base (unarmoredBase) are resolved through the converted live entries over randomized
// damage, sheets and selections. v1's code is retired (task M2): what v1 resolved with the archived v1 entries (the dialog's
// options, the arithmetic, blockers, costs, the kept and ended effects, Hope, Armor Slots, derived stats and the report) is pinned
// as a digest of that trace, recorded on the last v1 engine (it equalled the live entries' trace there). The host half is
// MitigationRulesTest and OnlineSessionServerTest (live v2 sheets).
import { describe, expect, it } from 'vitest';
import { createHash } from 'node:crypto';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { convertV1Automation, convertV1DmEffect, convertV1EffectInstance } from '../automation-v2/convert-v1';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import { sheetSources } from '../automation-v2/dispatch';
import type { Automation as V2Automation, Category, Effect } from '../automation-v2/schema';
import { syncAutomationState } from './automation-state';
import { mockCharacter, type CharacterSheet, type TraitName } from './data';
import { applyDamage, availableMitigations, computeDamage, mitigationBlocker, type DamageInput, type DamageResult } from './damage';
import { derivedStats, statBreakdown, syncResources } from './engine';
import type { Automation, EffectDef } from '../automation-v2/v1-types';

type Holder = { id?: string; name: string; automation?: Automation; features?: Holder[]; spells?: Holder[] };

/** A digest of everything a resolution showed and applied, comparable with the trace v1 recorded. */
const digest = (trace: unknown[]) => createHash('sha1').update(JSON.stringify(trace)).digest('hex');

/** A v1 effect instance as the data migration converts it. */
const migrated = (instance: Record<string, unknown>) => convertV1EffectInstance(instance) as unknown as CharacterSheet['effects'][number];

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
 * Resolves damage on a sheet holding the converted v2 instance, several hits in a row (so kept, preserved and ended effects carry
 * over); returns the applied count and the digest of everything the player sees and the sheet keeps.
 */
function resolveHeld(pair: HeldPair, seed: number, runs: number): { applied: number; digest: string } {
  const trace: unknown[] = [];
  let applied = 0;
  for (let run = 0; run < runs; run++) {
    const c = baseSheet(random(seed * 1000 + run));
    // A held v2 channel effect (its stored tags name the channel, task I7).
    for (const [i, name] of pair.held.entries())
      c.effects.push({ ...migrated({ id: `held-${i}`, name, kind: 'buff', until: 'manual', modifiers: [] }),
        ...name.startsWith('Channeling: ') && { group: 'channel', tags: ['channel', `channel:${name.replace('Channeling: ', '')}`] } } as never);
    c.effects.push(v2Instance(pair.v2, pair.entry, `held-v2-${run}`));
    expect(syncAutomationState(c)).toBeUndefined();
    syncResources(c);
    const next = random(seed * 7919 + run);
    for (let attempt = 0; attempt < 4; attempt++) {
      const options = availableMitigations(c);
      trace.push(listing(c));
      expect(options.every(m => !m.v2?.problem), `${pair.name}: ${options.map(m => m.v2?.problem).join('; ')}`).toBe(true);
      const type = next(2) ? 'magic' as const : 'physical' as const;
      const picks = options.map(() => next(3) > 0);
      const base = { damage: next(31), type, armor: next(2) === 1, armorCount: 1 + next(4) };
      const input: DamageInput = { ...base, selected: new Set(options.filter((_, i) => picks[i]).map(m => m.id)), rolls: {} };
      trace.push(options.map(m => mitigationBlocker(c, m, type, base.damage)));
      const d = dice(seed * 31 + run * 7 + attempt);
      const r = computeDamage(c, options, input, d);
      trace.push(normalized(r, options.map(m => m.id)));
      if (r.error || base.damage <= 0) continue;
      trace.push(applyDamage(c, r, type, d), state(c));
      expect(sheetSources(c).problems, `${pair.name} sources`).toEqual([]);
      applied++;
    }
  }
  return { applied, digest: digest(trace) };
}

/** The trace digests of the held effects, recorded from the archived v1 effects on the last v1 engine. */
const V1_HELD_DIGESTS: Record<string, string> = {
  'Last Bastion': '3e1f48a9e38391d08d79e84b67b1f479325c40b6', 'Night\'s Glamour': 'e9c1b87b7d97810e3739130a2ae4d887f2df9d3d',
  'Elemental Dominion: Earth': 'ee6c5654aef834c1406c7bf0bbd621f80f06b30d', 'Unstoppable': '8419c04d1c17b67528cbef1342130f9a98832b8c',
  'Circle of the Void': '407bcda0b0013ae9c7718dea52e8759a76d6ee16', 'Pastry Warmth': '919cf3467e7e2a2a20444795679ca75406894bd3',
  'Featherfall': '9d84665a8515431307943cbcc0b27c8b5a49fcba', 'Magic Immunity': '76870d558c26df43712a3f513f7a63cd07e8f11c',
  'Tekaira Armored Beetles': '3b54947529f5ca5d369a11939c3de3a703bc4939', 'Frenzied': '490c14ee8b0bad7c655fe2e812b4ab4f16e02a60',
  'Specter of the Dark': '0df6279728058e1c8e9c2c6d10f038091c2c49f8', 'Incorporeal (Soulweave Cloak)': '510b7e32c511901a2470ea232bec4deef822ea25',
  'Aegis: Physical Immunity': 'dcba827e6542cfd8edc02b5a2d61d43e3bf49d5c', 'Aegis: Magic Immunity': 'a9e7725d94154e3840a8d84e95a97860cb5151e6',
};

describe('L2c effect mitigation: an effect\'s own options resolve like the v1 effect\'s', () => {
  const pairs = heldPairs();

  it('finds every effect with mitigation of the newly live entries in both versions', () => {
    expect(pairs.map(pair => pair.name)).toEqual(['Last Bastion', 'Night\'s Glamour', 'Elemental Dominion: Earth', 'Unstoppable',
      'Circle of the Void', 'Pastry Warmth', 'Featherfall', 'Magic Immunity', 'Tekaira Armored Beetles', 'Frenzied',
      'Specter of the Dark', 'Incorporeal (Soulweave Cloak)', 'Aegis: Physical Immunity', 'Aegis: Magic Immunity']);
  });

  it.each(heldPairs().map((pair, i) => [pair.name, pair, i] as const))('%s', (_name, pair, i) => {
    const { applied, digest } = resolveHeld(pair, 300 + i, 25);
    expect(applied).toBeGreaterThan(10);
    expect(digest).toBe(V1_HELD_DIGESTS[pair.name]);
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
      const c = baseSheet(random(77));
      c.hp.slots = 6; c.hp.on = 0; c.stress.slots = 6; c.stress.on = 0; c.armorTrack.slots = 0; c.armorTrack.on = 0;
      c.effects.push(v2Instance(pair.v2, pair.entry, 'glamour'));
      const options = availableMitigations(c);
      const r = computeDamage(c, options, { damage: 30, type: 'physical', armor: false, selected: new Set(keep ? options.map(m => m.id) : []) }, () => 1);
      expect(applyDamage(c, r, 'physical', () => 1)).toBeTruthy();
      const held = c.effects.find(e => e.name === 'Night\'s Glamour');
      // The receipt the host's hp.marked reads when another option cleared the Stress the maintenance paid (v1's result).
      expect({ kept: !!held, stress: c.stress.on, receipt: held?.hpMaintenance }).toEqual({ kept: keep, stress: keep ? 1 : 0, receipt: keep ? 1 : undefined });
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
      trigger: { type: 'event', event: 'damage.before', activation: 'automatic' }, steps: [{ type: 'adjustDamage', operation: 'reduce', amount: 1 }],
      // Task TX3a: the row's name (the effect) and text, as the dialog showed them.
      texts: { name: 'Shielded', option: 'Shield' } }]);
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
  it.each([['blood-touched', 'Blood', 67, '65487fa564af14d148632ab1fc0ebd531439fc39'],
    ['valor-touched', 'Valor', 119, '329d1739c14f31efefbf158b2a5fe57931fece5f']] as const)('%s', (id, domain, v1Rewarded, v1Digest) => {
    const live = liveEntry('domain-cards', id);
    expect(JSON.stringify(live.automation)).toContain('"damage.after"');
    // An Armor Slot cost marks Armor too (v1 `noArmorMarked` reads it), and Overflowing armor gains Hope on an over-clear.
    const plating = convertV1Automation({ mitigation: [{ id: 'plate', label: 'Plate', cost: { armor: 1 }, reduce: 2 }] }, 'classes', '/automation') as unknown as Automation;
    const reservoir = convertV1Automation({ overflowHope: 1 }, 'armor', '/automation') as unknown as Automation;
    const trace: unknown[] = [];
    let rewarded = 0;
    for (let run = 0; run < 400; run++) {
      const setup = random(9000 + run);
      const c = baseSheet(setup);
      c.loadout.push(card(live.name, domain, structuredClone(live.automation)));
      // Other cards of the domain count toward the reward's loadout gate (4 or more).
      for (let i = setup(6); i > 0; i--) c.loadout.push(card(`${domain} card ${i}`, domain));
      c.features.push({ source: 'test', name: 'Plating', text: '', automation: structuredClone(plating) });
      if (setup(2)) c.activeArmor = { name: 'Reservoir', score: 3, major: 6, severe: 12, tier: 1, automation: structuredClone(reservoir) } as never;
      expect(syncAutomationState(c)).toBeUndefined();
      syncResources(c);
      const next = random(4242 + run);
      const type = next(2) ? 'magic' as const : 'physical' as const;
      const plate = next(2) === 1;
      const base = { damage: 1 + next(30), type, armor: next(2) === 1, armorCount: 1 };
      const outcome = (c: CharacterSheet) => {
        const options = availableMitigations(c);
        const r = computeDamage(c, options, { ...base, selected: new Set(plate ? options.map(m => m.id) : []), rolls: {} }, () => 1);
        return { r, report: r.error ? r.error : applyDamage(c, r, type, () => 1) };
      };
      const { report } = outcome(c);
      trace.push(report, state(c));
      if (typeof report === 'string' && report.includes(`${live.name}:`)) rewarded++;
    }
    // Recorded from the archived v1 card on the last v1 engine.
    expect(rewarded).toBe(v1Rewarded);
    expect(digest(trace)).toBe(v1Digest);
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
    const live = liveEntry('domain-cards', 'bare-bones');
    const sturdy = convertV1Automation({ modifiers: [{ stat: 'armorScore', value: 1 }, { stat: 'thresholds', value: 2 }] }, 'domain-cards', '/automation');
    const trace: unknown[] = [];
    for (let run = 0; run < 80; run++) {
      const next = random(600 + run);
      const c = baseSheet(next);
      c.traits = c.traits.map(trait => ({ ...trait, mod: next(5) - 1 }));
      c.loadout.push(card('Bare Bones', 'Valor', structuredClone(live.automation)));
      if (next(3) === 0) c.activeArmor = { name: 'Chainmail', score: 4, major: 7, severe: 15, tier: 1 } as never;
      if (next(2)) c.loadout.push(card('Sturdy', 'Valor', structuredClone(sturdy)));
      if (next(2)) c.effects.push(migrated({ id: 'str', name: 'Strong', kind: 'buff', until: 'manual', modifiers: [{ stat: 'trait.Strength' as TraitName, value: 1 }] }));
      expect(syncAutomationState(c)).toBeUndefined();
      trace.push(derivedStats(c), statBreakdown(c));
    }
    // Recorded from the archived v1 card on the last v1 engine.
    expect(digest(trace)).toBe('76b3cc4e6ad4044a3677588023f8247a98fce4b2');
  });
});
