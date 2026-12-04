import { describe, expect, it, vi } from 'vitest';
import { emptyCharacter, multiclassesOf } from './data';
import { addToSheet } from './compendium';
import { loadCharacter } from './persist';
import { classEntries, RulesData, subclassCard, subclassesOf } from './rules';
import { applyTestingBuild, defaultTestingBuild, testingBuildProblems } from './testing';
import { removeVitality } from './vitality';
import { transformationKeepsOneAncestryFeature } from './ancestry-swap';
import { testCatalog, testRulesData } from '../test-support/test-catalogs';

// The test catalogs: several classes with subclasses (some with all three stages), ancestries, transformations and cards up to level 10.
const load = (name: string) => testCatalog(name);
const data: RulesData = testRulesData();
/** The classes a testing build can take: those with a subclass. */
const buildable = (d: RulesData = data) => classEntries(d).filter(cls => subclassesOf(d, cls.name).length);
/** The class's first subclass with a mastery stage (a mastery build then adds all three), else its first subclass. */
const fullSubclass = (className: string) => subclassesOf(data, className).find(name => subclassCard(data, name, 'mastery'))
  ?? subclassesOf(data, className)[0];
const catalogIndex = { categories: ['classes', 'ancestries', 'communities', 'weapons', 'armor', 'consumables', 'domain-cards', 'transformations']
  .map(category => ({ category })) };
const tester = () => Object.assign(emptyCharacter('Test hero'), { testingCharacter: true });

describe('DM-marked testing characters', () => {
  it('retains permanent Vitality benefits without changing the fixed testing cards', () => {
    const c = tester();
    const b = defaultTestingBuild(data);
    applyTestingBuild(data, c, b);
    const hp = c.hp.slots, stress = c.stress.slots;
    const cards = c.loadout.map(card => card.name);
    c.vitalityBenefits = ['hp', 'stress'];
    applyTestingBuild(data, c, b);
    expect(c.hp.slots).toBe(hp + 1);
    expect(c.stress.slots).toBe(stress + 1);
    expect(c.loadout.map(card => card.name)).toEqual(cards);
    applyTestingBuild(data, c, b);
    expect(c.hp.slots).toBe(hp + 1);
    expect(c.effects.filter(effect => effect.vitality)).toHaveLength(1);
    removeVitality(c, c.effects.find(effect => effect.vitality)!, true);
    applyTestingBuild(data, c, b);
    expect(c.hp.slots).toBe(hp);
    expect(c.stress.slots).toBe(stress);
    expect(c.effects.some(effect => effect.vitality)).toBe(false);
    expect(c.loadout.map(card => card.name)).toEqual(cards);
  });
  it('accepts unrestricted integer traits and preserves them across rebuilds and reloads', async () => {
    const c = tester();
    const b = defaultTestingBuild(data);
    const traits = Object.fromEntries(c.traits.map((t, i) => [t.name, [-12, 0, 15, 15, 42, -3][i]]));
    applyTestingBuild(data, c, b, traits);
    expect(Object.fromEntries(c.traits.map(t => [t.name, t.mod]))).toEqual(traits);
    const next = buildable().find(cls => cls.name !== b.className)!;
    applyTestingBuild(data, c, { ...b, className: next.name, subclass: fullSubclass(next.name) });
    expect(Object.fromEntries(c.traits.map(t => [t.name, t.mod]))).toEqual(traits);
    expect(c.traits.filter(t => t.spellcast).map(t => t.name)).toEqual([subclassCard(data, c.testingBuild!.subclass, 'foundation')!.spellcastTrait]);
    vi.stubGlobal('fetch', vi.fn(async (url: string) => ({
      ok: true, json: async () => url.startsWith('/api/sheet/') ? { sheet: c, testingCharacter: true }
        : url === '/api/compendium' ? catalogIndex : load(url.slice('/api/compendium/'.length)),
    })));
    try {
      const loaded = await loadCharacter('a', 'Test hero');
      expect(Object.fromEntries(loaded.traits.map(t => [t.name, t.mod]))).toEqual(traits);
    } finally { vi.unstubAllGlobals(); }
  });

  it('rejects invalid trait values before changing the sheet', () => {
    const c = tester();
    const before = structuredClone(c);
    const traits = Object.fromEntries(c.traits.map(t => [t.name, 1]));
    for (const value of [NaN, Infinity, 1.5, Number.MAX_SAFE_INTEGER + 1]) {
      expect(() => applyTestingBuild(data, c, defaultTestingBuild(data), { ...traits, Agility: value })).toThrow('whole number');
      expect(c).toEqual(before);
    }
  });

  it('rejects ordinary sheets without mutating them', () => {
    const c = emptyCharacter('Normal');
    const before = structuredClone(c);
    expect(() => applyTestingBuild(data, c, defaultTestingBuild(data))).toThrow('DM-marked');
    expect(c).toEqual(before);
  });

  it('switches every class and activates every accessible card, including level 10 cards', () => {
    const c = tester();
    const levels = new Set<number>();
    expect(buildable().length).toBeGreaterThan(1);
    for (const cls of buildable()) {
      const b = { ...defaultTestingBuild(data), className: cls.name, subclass: fullSubclass(cls.name) };
      applyTestingBuild(data, c, b);
      expect(c.className).toBe(cls.name);
      if (subclassCard(data, b.subclass, 'mastery')) expect(c.features.some((f) => f.source.includes('Subclass mastery'))).toBe(true);
      expect(c.loadout.map((card) => card.name).sort()).toEqual(data.cards.filter((card) => c.domains.includes(card.domain!)).map((card) => card.name).sort());
      c.loadout.forEach(card => levels.add(card.level));
      expect(c.vault).toEqual([]);
      expect(c.testingCharacter).toBe(true);
    }
    // A level 10 test card sits in a domain of a test class: the loadout is not limited by level.
    expect(levels).toContain(10);
  });

  it('allows several multiclasses at level 1, replacing obsolete domains and features', () => {
    const c = tester();
    const b = defaultTestingBuild(data);
    b.level = 1;
    b.multiclasses = buildable().filter((cls) => cls.name !== b.className).slice(0, 3).map((cls) => ({
      className: cls.name, subclass: subclassesOf(data, cls.name)[0], stage: 'mastery', domain: cls.domains![0],
    }));
    expect(b.multiclasses.length).toBeGreaterThan(0);
    applyTestingBuild(data, c, b);
    expect(multiclassesOf(c)).toHaveLength(b.multiclasses.length);
    for (const m of b.multiclasses) {
      expect(c.domains).toContain(m.domain);
      expect(c.features.some((f) => f.source.includes(`Multiclass ${m.className}`))).toBe(true);
    }
    b.multiclasses = [];
    applyTestingBuild(data, c, b);
    expect(multiclassesOf(c)).toEqual([]);
    expect(c.features.some((f) => f.source.startsWith('Multiclass'))).toBe(false);
    expect(c.domains).toEqual(expect.arrayContaining(classEntries(data).find((cls) => cls.name === b.className)!.domains!));
    const duplicate = { ...b, multiclasses: [{ ...b, domain: c.domains[0] }] };
    expect(testingBuildProblems(data, duplicate)).toContain('Choose each class only once.');
  });

  it('can persist a build containing every class within the host sheet size limit', () => {
    const c = tester();
    const b = defaultTestingBuild(data);
    b.multiclasses = buildable().filter((cls) => cls.name !== b.className).map((cls) => ({
      className: cls.name, subclass: subclassesOf(data, cls.name)[0], stage: 'mastery', domain: cls.domains![0],
    }));
    applyTestingBuild(data, c, b);
    expect(multiclassesOf(c)).toHaveLength(buildable().length - 1);
    // The host's OnlineSessionServer.MAX_SHEET_BYTES (1 MiB; real level-10 sheets are 60-120 KB).
    expect(Buffer.byteLength(JSON.stringify(c), 'utf8')).toBeLessThan(1024 * 1024);
  });

  it('rebuilds mixed heritage, transformation, subclass stage and spellcast without losing personal data', () => {
    const c = tester();
    const b = defaultTestingBuild(data);
    applyTestingBuild(data, c, b);
    c.notes = 'Keep these notes';
    const equipment = structuredClone(c.activeWeapons);
    const next = buildable().find(cls => cls.name !== b.className)!;
    const [first, second] = data.ancestries.map(ancestry => ancestry.name);
    b.className = next.name;
    b.subclass = subclassesOf(data, next.name)[0];
    b.stage = 'foundation';
    b.ancestry = first;
    b.ancestry2 = second;
    b.community = data.communities[data.communities.length - 1].name;
    b.transformation = data.transformations.find(form => !transformationKeepsOneAncestryFeature(data.transformations, form.name))!.name;
    applyTestingBuild(data, c, b);
    expect(c.ancestry).toBe(`${first} / ${second}`);
    expect(c.heritage.some((f) => f.source === `Ancestry - ${first} (first)`)).toBe(true);
    expect(c.heritage.some((f) => f.source === `Ancestry - ${second} (second)`)).toBe(true);
    expect(c.heritage.some((f) => f.source === `Community - ${b.community}`)).toBe(true);
    expect(c.transformation).toBe(b.transformation);
    expect(c.features.some((f) => /Subclass (specialization|mastery)/.test(f.source))).toBe(false);
    expect(c.traits.filter((t) => t.spellcast).map((t) => t.name)).toEqual([subclassCard(data, b.subclass, 'foundation')!.spellcastTrait]);
    expect(c.notes).toBe('Keep these notes');
    expect(c.activeWeapons).toEqual(equipment);
    expect(c.vault).toEqual([]);
  });

  // A rebuild removes obsolete resource pools and starts the shared pools afresh.
  it('removes obsolete pools, usage and source effects', () => {
    const d = structuredClone(data);
    const cls = buildable(d)[0];
    cls.features = [{ name: 'Test pool', text: '' }];
    const c = tester();
    const b = defaultTestingBuild(d);
    applyTestingBuild(d, c, b);
    c.resources = { ...c.resources, testingPool: 6 };
    c.effects.push({ id: 'old', name: 'Old pool effect', kind: 'buff', source: 'Test pool - Spend' });
    c.effects.push({ id: 'locked', name: 'Test Locked Effect', kind: 'debuff', source: 'Test pool', lockedHp: 1, until: 'rest' });
    c.usage['feat:Test pool:action:spend'] = { used: 1, per: 'session' };
    const next = buildable(d)[1];
    applyTestingBuild(d, c, { ...b, className: next.name, subclass: subclassesOf(d, next.name)[0] });
    expect(c.resources?.testingPool).toBeUndefined();
    expect(c.usage['feat:Test pool:action:spend']).toBeUndefined();
    expect(c.effects.some((e) => e.id === 'old')).toBe(false);
    expect(c.effects.some((e) => e.id === 'locked')).toBe(true);
    expect(c.hp.on).toBeGreaterThanOrEqual(1);
  });

  it('uses the host marker on reload and refreshes automation, not a forged sheet marker', async () => {
    const c = tester();
    applyTestingBuild(data, c, defaultTestingBuild(data));
    const fetch = vi.fn(async (url: string) => {
      if (url.startsWith('/api/sheet/')) return { ok: true, json: async () => ({ sheet: c, testingCharacter: true }) };
      if (url === '/api/compendium') return { ok: true, json: async () => catalogIndex };
      return { ok: true, json: async () => load(url.slice('/api/compendium/'.length)) };
    });
    vi.stubGlobal('fetch', fetch);
    try {
      const loaded = await loadCharacter('a', 'Test hero');
      expect(loaded.testingCharacter).toBe(true);
      expect(loaded.testingBuild).toEqual(c.testingBuild);
      expect(loaded.loadout).toEqual(c.loadout.map((card) => ({ ...card, instanceId: expect.stringMatching(/^card-/) })));
      fetch.mockImplementation(async (url: string) => {
        if (url.startsWith('/api/sheet/')) return { ok: true, json: async () => ({ sheet: c, testingCharacter: false }) };
        if (url === '/api/compendium') return { ok: true, json: async () => ({ categories: [] }) };
        throw new Error('Unexpected request');
      });
      const normal = await loadCharacter('a', 'Test hero');
      expect(normal.testingCharacter).toBe(false);
      expect(normal.testingBuild).toBeUndefined();
    } finally { vi.unstubAllGlobals(); }
  });

  it('keeps test compendium cards active without duplicates while normal cards go to the vault', () => {
    const c = tester();
    applyTestingBuild(data, c, defaultTestingBuild(data));
    const card = data.cards.find((entry) => c.domains.includes(entry.domain!))!;
    const count = c.loadout.length;
    expect(addToSheet(c, 'domain-cards', card)).toContain('always active');
    expect(c.loadout).toHaveLength(count);
    expect(c.vault).toEqual([]);
    const normal = emptyCharacter('Normal');
    addToSheet(normal, 'domain-cards', card);
    expect(normal.loadout).toEqual([]);
    expect(normal.vault).toHaveLength(1);
  });
});
