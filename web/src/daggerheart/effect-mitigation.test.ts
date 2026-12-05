// Entry-level mitigation of automation sources. An effect's own mitigation options (with the options that keep the effect from
// its ends; one test effect per kind of option, test-mitigation-effects-card), a loadout card's damage rewards
// (test-wounded-hope-card, test-unmarked-armor-card) and its unarmored base (test-unarmored-base-card) are resolved over randomized
// damage, sheets and selections; the dialog's options, the arithmetic, blockers, costs, the kept and ended effects, Hope, Armor
// Slots, derived stats and the report are pinned as a digest of that trace (with the test texts). The host half is
// MitigationRulesTest and OnlineSessionServerTest.
import { describe, expect, it } from 'vitest';
import { createHash } from 'node:crypto';
import { testEntry } from '../test-support/test-catalogs';
import { sheetSources } from './automation/dispatch';
import type { Automation, Effect } from '../automation/schema';
import { syncAutomationState } from './automation-state';
import { mockCharacter, type CharacterSheet } from './data';
import { applyDamage, availableMitigations, computeDamage, mitigationBlocker, type DamageInput, type DamageResult } from './damage';
import { derivedStats, statBreakdown, syncResources } from './engine';
import FIXTURES from '../test-support/fixtures/daggerheart/effect-mitigation.json';

type Holder = { id?: string; name: string; automation?: Automation; features?: Holder[]; spells?: Holder[] };

/** A digest of everything a resolution showed and applied. */
const digest = (trace: unknown[]) => createHash('sha1').update(JSON.stringify(trace)).digest('hex');

/** A held effect instance without rules. */
const heldEffect = (id: string, name: string) =>
  ({ key: name, name, kind: 'buff', stacking: 'replaceKey', automation: { rules: [] }, id, until: 'manual' }) as unknown as CharacterSheet['effects'][number];

function random(seed: number) {
  let state = seed >>> 0;
  return (n: number) => { state = (state * 1664525 + 1013904223) >>> 0; return state % n; };
}

/** One seeded face per die, rolled in a fixed order. */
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

const testCard = (id: string) => testEntry<Holder>('domain-cards', id);

/** Every object of `value` (depth first) that `test` accepts. */
function walk<T>(value: unknown, test: (item: Record<string, unknown>) => boolean, out: T[] = []): T[] {
  if (Array.isArray(value)) value.forEach(item => walk(item, test, out));
  else if (value && typeof value === 'object') {
    if (test(value as Record<string, unknown>)) out.push(value as T);
    Object.values(value).forEach(item => walk(item, test, out));
  }
  return out;
}

/**
 * The test card whose actions each apply an effect with one kind of own mitigation option: an automatic halving (stacking), an
 * option that keeps the effect from its HP-marking end (`preserveOnHp`, `unlessOption`), damage dice that lower the marked HP, an
 * optional severity reduction, an automatic reduction with an option that keeps the effect from its damage end (`preserveOnDamage`),
 * an optional negation, armor blocking beside a threshold modifier, and a negation that removes its own effect.
 */
const EFFECTS_CARD = 'test-mitigation-effects-card';
/** Effects held beside a pair (a held channel effect, whose stored tags name the channel). */
const HELD: Record<string, string[]> = { 'Test Dice Ward': ['Channeling: Test'] };

interface HeldPair { entry: string; name: string; v2: Effect; held: string[] }

/** Each effect with mitigation of the test card. */
function heldPairs(): HeldPair[] {
  const source = testCard(EFFECTS_CARD);
  return walk<Effect>(source, item => typeof item.key === 'string' && typeof item.stacking === 'string'
    && JSON.stringify(item.automation ?? {}).includes('"damage.before"'))
    .map(v2 => ({ entry: source.name, name: v2.key, v2, held: HELD[v2.key] ?? [] }));
}

/** The stored instance the host's batch builds for an applied effect (AutomationBatch.apply). */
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
 * Resolves damage on a sheet holding the instance, several hits in a row (so kept, preserved and ended effects carry
 * over); returns the applied count and the digest of everything the player sees and the sheet keeps.
 */
function resolveHeld(pair: HeldPair, seed: number, runs: number): { applied: number; digest: string } {
  const trace: unknown[] = [];
  let applied = 0;
  for (let run = 0; run < runs; run++) {
    const c = baseSheet(random(seed * 1000 + run));
    // A held channel effect (its stored tags name the channel).
    for (const [i, name] of pair.held.entries())
      c.effects.push({ ...heldEffect(`held-${i}`, name),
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

/** The trace digests of the held effects. */
const HELD_DIGESTS: Record<string, string> = {
  'Test Halving Ward': 'a9d0878eed65dbe9cf3cd333fa4c0b41b1c5cf80', 'Test Maintained Veil': '23c4771ffc6ca04976a8756c1dfb282c401e7c2b',
  'Test Dice Ward': 'fcf8d86ae92785bce8cf0d6c6812497a0c86da7c', 'Test Severity Ward': 'e4afd9c80f543ded06df3f1625a815735c15b0d4',
  'Test Kept Shell': '12f35ccab8e8d43095a62fcf444dfa249095371e', 'Test Optional Negation': 'fb898404f3d3e89d40daa5f1774783e75c6eb727',
  'Test Armor Breaker': '3096b1f86e0cd38d3be555b9bf599c14de389ba9', 'Test One-Shot Immunity': 'dd516182dea78d41b87e30ca0372ae40e2b547a0',
};

describe('effect mitigation: an effect\'s own options', () => {
  const pairs = heldPairs();

  it('finds the effect of every action of the test card', () => {
    expect(pairs).toHaveLength(testCard(EFFECTS_CARD).automation!.rules.length);
  });

  it.each(heldPairs().map((pair, i) => [pair.name, pair, i] as const))('%s', (_name, pair, i) => {
    const { applied, digest } = resolveHeld(pair, 300 + i, 25);
    expect(applied).toBeGreaterThan(10);
    expect(digest).toBe(HELD_DIGESTS[pair.name]);
  }, 120_000);

  it('keeps an effect when its option is applied and ends it otherwise (preserveOnHp)', () => {
    const pair = pairs.find(item => item.name === 'Test Maintained Veil')!;
    for (const keep of [true, false]) {
      const c = baseSheet(random(77));
      c.hp.slots = 6; c.hp.on = 0; c.stress.slots = 6; c.stress.on = 0; c.armorTrack.slots = 0; c.armorTrack.on = 0;
      c.effects.push(v2Instance(pair.v2, pair.entry, 'glamour'));
      const options = availableMitigations(c);
      const r = computeDamage(c, options, { damage: 30, type: 'physical', armor: false, selected: new Set(keep ? options.map(m => m.id) : []) }, () => 1);
      expect(applyDamage(c, r, 'physical', () => 1)).toBeTruthy();
      const held = c.effects.find(e => e.name === pair.name);
      // The receipt the host's hp.marked reads when another option cleared the Stress the maintenance paid.
      expect({ kept: !!held, stress: c.stress.on, receipt: held?.hpMaintenance }).toEqual({ kept: keep, stress: keep ? 1 : 0, receipt: keep ? 1 : undefined });
    }
  });
});

const card = (name: string, domain: string, automation?: unknown) =>
  ({ level: 1, domain, type: 'Ability', name, text: '', recall: 0, ...automation !== undefined && { automation } }) as never;

describe('damage rewards gated by the loadout\'s domain count', () => {
  // test-wounded-hope-card: gain a Hope after marking 2+ HP; test-unmarked-armor-card: clear an Armor Slot after marking HP without
  // marking armor. Both need 4 or more cards of their domain in the loadout.
  it.each([['test-wounded-hope-card', 67, 'a925df0a7da995bd3bfb3cd8752dbd876fdefce6'],
    ['test-unmarked-armor-card', 119, 'ae588481f214c441a6af0fd98f417cde5fda67a8']] as const)('%s', (id, expectedRewarded, expectedDigest) => {
    const live = testCard(id) as Holder & { domain: string };
    const domain = live.domain;
    expect(JSON.stringify(live.automation)).toContain('"damage.after"');
    // An Armor Slot cost marks Armor too (the reward's unmarked-Armor gate reads it), and Overflowing armor gains Hope on an
    // over-clear: Plating reduces by 2 for an Armor Slot, the Reservoir armor gains 1 Hope on an over-clear.
    const plating = FIXTURES.plating as unknown as Automation;
    const reservoir = FIXTURES.reservoir as unknown as Automation;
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
    expect(rewarded).toBe(expectedRewarded);
    expect(digest(trace)).toBe(expectedDigest);
  });

  it('names a damage rule it cannot apply instead of dropping it, and applies nothing of it', () => {
    const source = testCard('test-wounded-hope-card') as Holder & { domain: string };
    const live = structuredClone(source.automation)!;
    const rule = live.rules.find(item => item.id === 'damage-reward-1')!;
    rule.steps.push({ type: 'report', text: '{x}', values: { x: { expr: 'actor.level / (actor.level - actor.level)' } } });
    const c = baseSheet(random(5));
    c.hp.on = 0; c.hp.slots = 6; c.hope.on = 0;
    c.loadout.push(card(source.name, source.domain, live));
    for (let i = 1; i <= 3; i++) c.loadout.push(card(`${source.domain} card ${i}`, source.domain));
    expect(syncAutomationState(c)).toBeUndefined();
    const r = computeDamage(c, availableMitigations(c), { damage: 30, type: 'physical', armor: false, selected: new Set() }, () => 1);
    const report = applyDamage(c, r, 'physical', () => 1)!;
    expect(report).toMatch(new RegExp(`${source.name}: damage-reward-1 was not applied \\(.*zero`, 'i'));
    expect(c.hope.on).toBe(0);
  });
});

describe('unarmored base', () => {
  it('derives the Armor Score, thresholds and their breakdown with and without armor', () => {
    const live = testCard('test-unarmored-base-card');
    // Sturdy: +1 Armor Score and +2 thresholds.
    const sturdy = FIXTURES.sturdy;
    const trace: unknown[] = [];
    for (let run = 0; run < 80; run++) {
      const next = random(600 + run);
      const c = baseSheet(next);
      c.traits = c.traits.map(trait => ({ ...trait, mod: next(5) - 1 }));
      c.loadout.push(card(live.name, 'Valor', structuredClone(live.automation)));
      if (next(3) === 0) c.activeArmor = { name: 'Chainmail', score: 4, major: 7, severe: 15, tier: 1 } as never;
      if (next(2)) c.loadout.push(card('Sturdy', 'Valor', structuredClone(sturdy)));
      if (next(2)) c.effects.push({ key: 'Strong', name: 'Strong', kind: 'buff', stacking: 'replaceKey', automation: { rules: [{ id: 'modifiers-0',
        trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'trait.Strength', value: 1 }] }] }, id: 'str', until: 'manual' } as never);
      expect(syncAutomationState(c)).toBeUndefined();
      trace.push(derivedStats(c), statBreakdown(c));
    }
    expect(digest(trace)).toBe('ab854fec33565de966dbe5fce96e26632c743e88');
  });
});
