// O1: v2 passive modifier operations fold into derived sheet values with v1 parity.
// Each scenario builds a v1-authored sheet with every source converted to v2 through convert-v1.ts, and compares every
// derived value and breakdown (including conditional and effect-gated modifiers) against a snapshot of the values the
// v1-only sheet produced (the v1 engine and the v1/v2 mixes are retired, task M2).
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Automation } from '../automation-v2/convert-v1';
import { passiveStatValues, sheetActor } from '../automation-v2/dispatch';
import type { Automation as V2Automation, Category, Rule } from '../automation-v2/schema';
import { installFakeDom, type FakeElement } from '../automation-v2/test-dom';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, TRAIT_ORDER, type CharacterSheet, type DomainCard, type TraitName } from './data';
import { derivedStat, derivedStats, setGmFear, statBreakdown, statProblems, statSources, syncDerived, traitContributions, traitTotal, withDerivedValues, type ActiveEffect } from './engine';
import { setDisabledCopycatSources } from './copycat';
import { renderSheetView, SheetBus } from './view';
import type { Automation } from '../automation-v2/v1-types';

afterEach(() => { setGmFear(0); setDisabledCopycatSources([]); vi.unstubAllGlobals(); vi.restoreAllMocks(); });

type Row = { name: string; automation?: Automation; modifiers?: unknown; instanceId?: string };

/** Every v1 source of the fixture sheet, with the category its automation converts under. */
interface SourceRef { id: string; category: Category; row: (c: CharacterSheet) => Row | undefined; effect?: boolean }

const SOURCES: SourceRef[] = [
  { id: 'feature', category: 'classes', row: c => c.features[0] },
  { id: 'heritage', category: 'ancestries', row: c => c.heritage[0] },
  { id: 'card', category: 'domain-cards', row: c => c.loadout[0] },
  { id: 'armor', category: 'armor', row: c => c.activeArmor ?? undefined },
  { id: 'weapon', category: 'weapons', row: c => c.activeWeapons[0] },
  { id: 'item', category: 'items', row: c => c.inventory[0] },
  { id: 'empty-item', category: 'items', row: c => c.inventory[1] },
  { id: 'vault', category: 'domain-cards', row: c => c.vault[0] },
  { id: 'carried', category: 'weapons', row: c => c.carriedWeapons[0] },
  { id: 'formula', category: 'classes', row: c => c.features[1] },
  { id: 'effect', category: 'classes', row: c => c.effects.find(e => e.name === 'Rage'), effect: true },
  { id: 'ward', category: 'classes', row: c => c.effects.find(e => e.name === 'Ward'), effect: true },
];

function card(name: string, domain: string, automation?: Automation): DomainCard {
  return { level: 1, domain, type: 'Ability', name, text: '', recall: 0, ...(automation ? { automation } : {}) };
}

interface Scenario { hope: number; hpMarked: number; stressMarked: number; armorMarked: number; rage: boolean; blades: number;
  armor: boolean; fear: number }

/** A v1 sheet exercising unconditional, conditional, effect-gated, cross-stat and inactive modifiers. */
function v1Sheet(s: Scenario): CharacterSheet {
  const c = emptyCharacter('Parity');
  c.className = 'Guardian';
  c.level = 4;
  c.evasion = 10;
  c.hp = { slots: 6, total: 12, on: s.hpMarked };
  c.stress = { slots: 6, total: 12, on: s.stressMarked };
  c.hope.on = s.hope;
  c.proficiency.on = 2;
  c.traits.find(t => t.name === 'Agility')!.mod = 2;
  c.traits.find(t => t.name === 'Strength')!.mod = 1;
  c.traits.find(t => t.name === 'Knowledge')!.mod = -1;
  c.traits.find(t => t.name === 'Knowledge')!.spellcast = true;
  c.features = [
    { source: 'Class', name: 'Steady Footing', text: '', automation: {
      modifiers: [{ stat: 'evasion', value: 1 }, { stat: 'trait.Agility', value: 1 }],
      conditionalModifiers: [{ stat: 'traits', value: 1, hopeMin: 3 }, { stat: 'thresholds', value: '@tier', requiresArmor: true }],
    } },
    { source: 'Subclass', name: 'Reckoning', text: '', automation: {
      modifiers: [{ stat: 'majorThreshold', value: '@total_proficiency' }, { stat: 'evasion', value: '@hope', max: 2 },
        { stat: 'trait.Presence', value: '@total_knowledge' }, { stat: 'armorScore', value: '@fear', divisor: 3 },
        { stat: 'severeThreshold', markedStressMultiplier: 1 }],
    } },
  ];
  c.heritage = [{ source: 'Ancestry', name: 'Thick Hide', text: '', automation: {
    modifiers: [{ stat: 'majorThreshold', value: 2 }, { stat: 'severeThreshold', value: '@level', divisor: 3, round: 'up' }],
  } }];
  c.loadout = [
    card('Battle Focus', 'Blade', { conditionalModifiers: [{ stat: 'proficiency', value: 1, requiresEffect: 'Rage' },
      { stat: 'loadoutMax', value: 1, loadoutDomain: { domain: 'blade', min: 2 } }] }),
    ...Array.from({ length: s.blades }, (_, i) => card(`Blade ${i + 1}`, 'Blade')),
  ];
  c.vault = [card('Stored Power', 'Bone', { modifiers: [{ stat: 'evasion', value: 10 }] })];
  if (s.armor) c.activeArmor = { name: 'Chain Mail', score: 4, major: 7, severe: 15, tier: 1,
    automation: { modifiers: [{ stat: 'evasion', value: -1 }, { stat: 'armorScore', value: 1, hopeMin: 2 }] } };
  c.armorTrack = { slots: s.armor ? 5 : 0, total: 12, on: Math.min(s.armorMarked, s.armor ? 5 : 0) };
  c.activeWeapons = [{ name: 'Rapier', slot: 'Primary', damageType: 'phys', trait: 'Presence', range: 'Melee', damage: 'd8',
    hands: 1, tier: 1, feature: { name: 'Quick', text: '' },
    automation: { modifiers: [{ stat: 'evasion', traitValue: 'Agility', divisor: 2, min: 1, max: 3 }] } }];
  c.carriedWeapons = [{ name: 'Spare Blade', slot: 'Primary', damageType: 'phys', trait: 'Agility', range: 'Melee', damage: 'd6',
    hands: 1, tier: 1, automation: { modifiers: [{ stat: 'evasion', value: 10 }] } }];
  c.inventory = [
    { name: 'Charm', note: '', type: 'gear', qty: 1, automation: { modifiers: [{ stat: 'severeThreshold', markedHpMultiplier: 1 },
      { stat: 'trait.Finesse', markedHpDivisor: 2 }] } },
    { name: 'Spent Charm', note: '', type: 'gear', qty: 0, automation: { modifiers: [{ stat: 'evasion', value: 10 }] } },
  ] as CharacterSheet['inventory'];
  if (s.rage) c.effects.push({ id: 'rage-1', name: 'Rage', kind: 'buff', until: 'scene',
    modifiers: [{ stat: 'trait.Strength', value: 2 }, { stat: 'armorScore', value: 1, armorFull: true }] } as ActiveEffect);
  c.effects.push({ id: 'ward-1', name: 'Ward', kind: 'buff', until: 'manual', modifiers: [{ stat: 'evasion', value: 1 }] } as ActiveEffect);
  setGmFear(s.fear);
  return c;
}

/** Converts the chosen sources of a sheet to v2 with the v1 converter, then assigns instance IDs. */
function withV2(c: CharacterSheet, convert: ReadonlySet<string>): CharacterSheet {
  for (const ref of SOURCES) {
    if (!convert.has(ref.id)) continue;
    const row = ref.row(c);
    if (!row) continue;
    if (ref.effect) {
      (row as { automation?: unknown }).automation = convertV1Automation({ modifiers: row.modifiers }, ref.category, `/effects/${ref.id}`);
      delete row.modifiers;
    } else {
      row.automation = convertV1Automation(row.automation, ref.category, `/${ref.id}`) as unknown as Automation;
    }
  }
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** Every derived value and breakdown the sheet shows or uses. */
function derivedView(c: CharacterSheet) {
  const traits = Object.fromEntries(TRAIT_ORDER.map(name => [name, traitTotal(c, name)]));
  return {
    derived: derivedStats(c),
    traits,
    breakdown: statBreakdown(c),
    traitSources: Object.fromEntries(TRAIT_ORDER.map(name => [name, statSources(c, `trait.${name}`, 'traits')])),
    traitContributions: Object.fromEntries(TRAIT_ORDER.map(name => [name, traitContributions(c, name)])),
    proficiency: statSources(c, 'proficiency'),
    loadoutMax: statSources(c, 'loadoutMax'),
    actorStats: sheetActor(c, 'self').stats,
    problems: statProblems(c, 'evasion', 'armorScore', 'thresholds', 'majorThreshold', 'severeThreshold', 'proficiency',
      'loadoutMax', 'traits', ...TRAIT_ORDER.map(name => `trait.${name}`)),
  };
}

const SCENARIOS: Scenario[] = [
  { hope: 1, hpMarked: 0, stressMarked: 0, armorMarked: 0, rage: false, blades: 0, armor: true, fear: 0 },
  { hope: 3, hpMarked: 3, stressMarked: 2, armorMarked: 5, rage: true, blades: 1, armor: true, fear: 7 },
  { hope: 6, hpMarked: 5, stressMarked: 6, armorMarked: 2, rage: true, blades: 3, armor: false, fear: 12 },
  { hope: 2, hpMarked: 1, stressMarked: 1, armorMarked: 5, rage: false, blades: 2, armor: true, fear: 3 },
];

const ALL = new Set(SOURCES.map(ref => ref.id));

describe('O1 v2 passive modifiers in derived values', () => {
  it.each(SCENARIOS.map((scenario, i) => ({ i, scenario })))('matches the v1-only sheet (scenario $i)', ({ scenario }) => {
    const view = derivedView(withV2(v1Sheet(scenario), ALL));
    expect(view.problems).toEqual([]);
    expect(view).toMatchSnapshot();
  });

  it('includes conditional, effect-gated and cross-stat modifiers in the compared values', () => {
    const off = derivedView(withV2(v1Sheet(SCENARIOS[0]), ALL));
    const on = derivedView(withV2(v1Sheet(SCENARIOS[1]), ALL));
    // Rage (effect-gated proficiency), Blade count (loadout gate), Hope (hopeMin) and armorFull all switch on.
    expect(on.derived.proficiency - off.derived.proficiency).toBe(1);
    expect(on.derived.loadoutMax - off.derived.loadoutMax).toBe(1);
    expect(on.traits.Strength).toBe(1 + 2 + 1);
    expect(off.traits.Strength).toBe(1);
    expect(on.breakdown.armor).toContainEqual({ label: 'Rage', value: 1 });
    expect(on.breakdown.evasion).toContainEqual({ label: 'Rapier - Quick', value: 2 });
    expect(on.breakdown.evasion).not.toContainEqual(expect.objectContaining({ label: 'Stored Power' }));
    expect(on.breakdown.evasion).not.toContainEqual(expect.objectContaining({ label: 'Spare Blade' }));
    expect(on.breakdown.evasion).not.toContainEqual(expect.objectContaining({ label: 'Spent Charm' }));
    // Presence reads the derived Knowledge total (which itself includes the all-traits bonus) plus that bonus.
    expect(on.traits.Presence).toBe(on.traits.Knowledge + 1);
    const blades = derivedView(withV2(v1Sheet({ ...SCENARIOS[0], blades: 2 }), new Set(['card'])));
    expect(blades.derived.loadoutMax).toBe(6);
  });

  it('matches the rendered traits, Evasion, thresholds and breakdown tooltips', async () => {
    const rendered: string[][] = [];
    for (const subset of [ALL]) {
      installFakeDom();
      const c = withV2(v1Sheet(SCENARIOS[1]), subset);
      c.mancer = { done: true };
      const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onLog: () => {} }) as unknown as FakeElement;
      const tips: string[] = [];
      for (const vital of root.querySelectorAll('.has-src')) {
        await vital.dispatch('mouseenter');
        tips.push(root.querySelector('.stat-tooltip')?.text() ?? '');
      }
      rendered.push([...root.querySelectorAll('div.trait').map(tile => tile.text()), root.querySelector('section.vitals')!.text(), ...tips]);
    }
    expect(rendered[0]).toMatchSnapshot();
    expect(rendered[0].some(text => text.includes('Rapier - Quick'))).toBe(true);
  });
});

function v2Feature(c: CharacterSheet, name: string, rules: Rule[]): V2Automation {
  const automation: V2Automation = { rules };
  c.features.push({ source: 'Class', name, text: '', automation: automation as unknown as Automation });
  return automation;
}

describe('O1 v2 passive grants and failures', () => {
  it('folds source-lifetime HP/Stress grants into capacity like v1 hpSlots/stressSlots modifiers and reverses them', () => {
    const run = (hope: number) => {
      const c = emptyCharacter('Capacity');
      c.hp = { slots: 6, total: 12, on: 2 };
      c.stress = { slots: 6, total: 12, on: 0 };
      c.hope.on = hope;
      v2Feature(c, 'Vigor', [
        { id: 'hp', trigger: { type: 'passive' }, steps: [{ type: 'grant', stat: 'hp', amount: 2, lifetime: 'source' }] },
        { id: 'stress', trigger: { type: 'passive' }, condition: { expr: 'actor.tracks.hope.current >= 3' },
          steps: [{ type: 'grant', stat: 'stress', amount: 1, lifetime: 'source' }] },
      ]);
      expect(syncAutomationState(c)).toBeUndefined();
      syncDerived(c);
      const applied = { hp: c.hp.slots, stress: c.stress.slots, capacity: structuredClone(c.capacityApplied) };
      c.features = [];
      syncDerived(c);
      return { applied, removed: { hp: c.hp.slots, stress: c.stress.slots, capacity: c.capacityApplied } };
    };
    // The values v1's hpSlots/stressSlots (hopeMin 3) effect modifiers produced.
    expect(run(1)).toEqual({ applied: { hp: 8, stress: 6, capacity: { hp: 2, stress: 0 } }, removed: { hp: 6, stress: 6, capacity: undefined } });
    expect(run(4)).toEqual({ applied: { hp: 8, stress: 7, capacity: { hp: 2, stress: 1 } }, removed: { hp: 6, stress: 6, capacity: undefined } });
  });

  it('folds stat grants, Armor slot grants, branches, loops and template-free locals', () => {
    const c = emptyCharacter('Native');
    c.evasion = 9;
    c.hope.on = 4;
    c.ancestry = 'Elf / Human';
    c.activeArmor = { name: 'Leather', score: 3, tier: 1 };
    v2Feature(c, 'Native', [
      { id: 'grant', trigger: { type: 'passive' }, steps: [{ type: 'grant', stat: 'evasion', amount: 1, lifetime: 'source' },
        { type: 'grant', stat: 'armor', amount: 2, lifetime: 'source' }] },
      { id: 'branch', trigger: { type: 'passive' }, steps: [
        { type: 'let', value: { expr: 'actor.tracks.hope.current' }, as: 'hope' },
        { type: 'branch', condition: { expr: 'results.hope >= 3' },
          then: [{ type: 'modify', stat: 'majorThreshold', value: { expr: 'results.hope' } }],
          else: [{ type: 'modify', stat: 'majorThreshold', value: -10 }] },
        { type: 'forEach', collection: { expr: 'character.ancestries' }, item: 'n', maxIterations: 3,
          steps: [{ type: 'modify', stat: 'trait.Instinct', value: { expr: 'count(character.ancestries)' } }] },
      ] },
    ]);
    expect(syncAutomationState(c)).toBeUndefined();
    expect(statProblems(c, 'evasion', 'armorScore', 'majorThreshold', 'trait.Instinct')).toEqual([]);
    const derived = derivedStats(c);
    expect(derived.evasion).toBe(10);
    expect(derived.armorSlots).toBe(5);
    expect(derived.major).toBe(3 + 4 + 1 + 4);
    expect(traitTotal(c, 'Instinct')).toBe(4);
    expect(statBreakdown(c).armor).toEqual([{ label: 'Leather', value: 3 }, { label: 'Native', value: 2 }]);
  });

  it('evaluates only the steps for the requested stat, so unrelated stat reads do not form cycles', () => {
    const c = emptyCharacter('Cross');
    c.evasion = 8;
    c.activeArmor = { name: 'Leather', score: 3, tier: 1 };
    v2Feature(c, 'Cross', [{ id: 'both', trigger: { type: 'passive' }, steps: [
      { type: 'modify', stat: 'evasion', value: { expr: 'actor.stats.armorScore' } },
      { type: 'modify', stat: 'armorScore', value: 1 },
    ] }]);
    expect(syncAutomationState(c)).toBeUndefined();
    expect(derivedStats(c)).toMatchObject({ armorSlots: 4, evasion: 12 });
    expect(statProblems(c, 'evasion', 'armorScore')).toEqual([]);
  });

  it('reports a modifier that reads its own total, and evaluation failures, as visible breakdown problems', () => {
    const c = emptyCharacter('Broken');
    c.evasion = 8;
    v2Feature(c, 'Mirror', [{ id: 'self', trigger: { type: 'passive' },
      steps: [{ type: 'modify', stat: 'evasion', value: { expr: 'actor.stats.evasion' } }] }]);
    v2Feature(c, 'Divider', [{ id: 'div', trigger: { type: 'passive' },
      steps: [{ type: 'modify', stat: 'evasion', value: { expr: '6 / actor.tracks.hp.marked' } }] }]);
    v2Feature(c, 'Fine', [{ id: 'ok', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: 2 }] }]);
    expect(syncAutomationState(c)).toBeUndefined();
    expect(derivedStats(c).evasion).toBe(10);
    const rows = statBreakdown(c).evasion;
    expect(rows.filter(row => !row.problem)).toEqual([{ label: 'Base', value: 8 }, { label: 'Fine', value: 2 }]);
    expect(rows.filter(row => row.problem).map(row => row.label)).toEqual(['Mirror', 'Divider']);
    expect(rows.find(row => row.label === 'Mirror')!.problem).toMatch(/depends on its own total/);
    expect(rows.find(row => row.label === 'Divider')!.problem).toMatch(/\/rules\/0\/steps\/0\/value/);
  });

  it('reports a v2 source without an instance ID or with invalid automation instead of skipping it', () => {
    const c = emptyCharacter('Unsynced');
    c.evasion = 8;
    const automation = v2Feature(c, 'Late', [{ id: 'm', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: 2 }] }]);
    expect(passiveStatValues(c, [automation], ['evasion']).get(automation)).toEqual({ value: 0,
      problem: expect.stringMatching(/no instance ID/) });
    expect(statProblems(c, 'evasion')).toEqual([{ label: 'Late', value: 0, problem: expect.stringMatching(/no instance ID/) }]);
    expect(syncAutomationState(c)).toBeUndefined();
    expect(derivedStats(c).evasion).toBe(10);
    (automation.rules[0].steps[0] as { stat: string }).stat = 'speed';
    const invalid = { rules: structuredClone(automation.rules) };
    c.features[0].automation = invalid as unknown as Automation;
    expect(derivedStats(c).evasion).toBe(8);
    expect(statProblems(c, 'evasion')).toEqual([{ label: 'Late', value: 0, problem: expect.stringMatching(/Invalid v2 automation/) }]);
  });

  it('renders breakdown problems in the stat tooltip', async () => {
    installFakeDom();
    const c = emptyCharacter('Tooltip');
    c.mancer = { done: true };
    c.evasion = 8;
    v2Feature(c, 'Mirror', [{ id: 'self', trigger: { type: 'passive' },
      steps: [{ type: 'modify', stat: 'evasion', value: { expr: 'actor.stats.evasion' } }] }]);
    expect(syncAutomationState(c)).toBeUndefined();
    const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onLog: () => {} }) as unknown as FakeElement;
    const evasion = root.querySelector('.v-e')!;
    expect(evasion.classList.contains('src-problem')).toBe(true);
    await evasion.dispatch('mouseenter');
    expect(root.querySelector('.stat-tooltip .sr.problem')!.text()).toMatch(/^Mirror: .*depends on its own total/);
  });

  it('exposes folded totals to v2 workflows through the sheet actor', () => {
    const c = emptyCharacter('Actor');
    c.traits.find(t => t.name === ('Finesse' satisfies TraitName))!.mod = 1;
    v2Feature(c, 'Nimble', [{ id: 'm', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'traits', value: 1 },
      { type: 'modify', stat: 'proficiency', value: 2 }] }]);
    expect(syncAutomationState(c)).toBeUndefined();
    expect(sheetActor(c, 'self').stats).toMatchObject({ proficiency: 3, traits: { Finesse: 2, Agility: 1 } });
  });
});

const passive = (id: string, steps: Rule['steps'], condition?: Rule['condition']): Rule =>
  ({ id, trigger: { type: 'passive' }, ...(condition ? { condition } : {}), steps });

describe('O1 review: cycles, whole numbers, caching and other sources', () => {
  function crossCycle() {
    const c = emptyCharacter('Cycle');
    c.evasion = 8;
    c.proficiency.on = 1;
    v2Feature(c, 'Alpha', [passive('a', [{ type: 'modify', stat: 'evasion', value: { expr: 'actor.stats.proficiency' } }])]);
    v2Feature(c, 'Beta', [passive('b', [{ type: 'modify', stat: 'proficiency', value: { expr: 'actor.stats.evasion' } }])]);
    v2Feature(c, 'Gamma', [passive('g', [{ type: 'modify', stat: 'severeThreshold', value: { expr: 'actor.stats.evasion' } }])]);
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  it('reports a cross-source, cross-stat cycle on every stat involved, with no partial contribution, in any order', () => {
    const orders: Array<(c: CharacterSheet) => number[]> = [
      c => [derivedStat(c, 'evasion'), derivedStat(c, 'proficiency')],
      c => [derivedStat(c, 'proficiency'), derivedStat(c, 'evasion')].reverse(),
      c => withDerivedValues(c, () => [derivedStat(c, 'evasion'), derivedStat(c, 'proficiency')]),
      c => withDerivedValues(c, () => [derivedStat(c, 'proficiency'), derivedStat(c, 'evasion')].reverse()),
      c => withDerivedValues(c, () => [derivedStat(c, 'severe'), derivedStat(c, 'evasion'), derivedStat(c, 'proficiency')].slice(1)),
      c => withDerivedValues(c, () => [derivedStat(c, 'severe'), derivedStat(c, 'proficiency'), derivedStat(c, 'evasion')].slice(1).reverse()),
    ];
    for (const read of orders) expect(read(crossCycle())).toEqual([8, 1]);
    for (const warm of [undefined, 'evasion', 'proficiency', 'severe'] as const) {
      const c = crossCycle();
      const problems = withDerivedValues(c, () => {
        if (warm) derivedStat(c, warm);
        return { evasion: statProblems(c, 'evasion'), proficiency: statProblems(c, 'proficiency'), severe: statSources(c, 'severeThreshold') };
      });
      expect(problems.evasion, `after ${warm}`).toEqual([{ label: 'Alpha', value: 0, problem: expect.stringMatching(/evasion -> proficiency -> evasion/) }]);
      expect(problems.proficiency, `after ${warm}`).toEqual([{ label: 'Beta', value: 0,
        problem: expect.stringMatching(/proficiency -> evasion -> proficiency/) }]);
      // A stat outside the cycle reads the cycle-free total.
      expect(problems.severe, `after ${warm}`).toEqual([{ label: 'Gamma', value: 8 }]);
    }
  });

  it('rejects non-integer v2 values visibly, as v1 values are whole numbers, and keeps explicit rounding', () => {
    const c = emptyCharacter('Fraction');
    c.level = 4;
    c.evasion = 8;
    v2Feature(c, 'Third', [passive('ok', [{ type: 'modify', stat: 'evasion', value: 1 }]),
      passive('third', [{ type: 'modify', stat: 'evasion', value: { expr: 'actor.level / 3' } }])]);
    v2Feature(c, 'Rounded', [passive('r', [{ type: 'modify', stat: 'evasion', value: { expr: 'floor(actor.level / 3)' } }])]);
    expect(syncAutomationState(c)).toBeUndefined();
    expect(derivedStats(c).evasion).toBe(9);
    expect(statSources(c, 'evasion')).toEqual([{ label: 'Rounded', value: 1 }]);
    expect(statProblems(c, 'evasion')).toEqual([{ label: 'Third', value: 0, problem: expect.stringMatching(/whole number, got 1\.33/) }]);
  });

  it('does not serve memoized values after the sheet changes', () => {
    const c = emptyCharacter('Cache');
    c.evasion = 8;
    c.mancer = { done: true };
    v2Feature(c, 'Hopeful', [passive('h', [{ type: 'modify', stat: 'evasion', value: { expr: 'actor.tracks.hope.current' } }])]);
    expect(syncAutomationState(c)).toBeUndefined();
    expect(withDerivedValues(c, () => [derivedStat(c, 'evasion'), derivedStat(c, 'evasion')])).toEqual([10, 10]);
    c.hope.on = 5;
    expect(derivedStat(c, 'evasion')).toBe(13);
    expect(statBreakdown(c).evasion).toContainEqual({ label: 'Hopeful', value: 5 });
    installFakeDom();
    const evasion = (root: FakeElement) => root.querySelector('.mini-evasion .md')?.text() ?? root.querySelector('.v-e')!.text();
    const first = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onLog: () => {} }) as unknown as FakeElement;
    expect(evasion(first)).toContain('13');
    c.hope.on = 1;
    const second = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onLog: () => {} }) as unknown as FakeElement;
    expect(evasion(second)).toContain('9');
    expect(evasion(second)).not.toContain('13');
  });

  it('folds v2 companion training and effect features, honoring the disabled source actor gate', () => {
    const run = (disabled: boolean) => {
      const c = emptyCharacter('Ranger');
      c.evasion = 8;
      const auto = { modifiers: [{ stat: 'evasion', value: 2 }] } as Automation;
      const make = (path: string) => convertV1Automation(auto, 'classes', path) as unknown as Automation;
      c.features = [{ source: 'Class', name: 'Companion', text: '', automation: { rules: [{ id: 'companion', trigger: { type: 'passive' },
        steps: [{ type: 'companion', evasion: 10, stress: 2, maxStress: 6, damage: 'd6', range: 'Melee', dice: ['d6'], ranges: ['Melee'],
          options: [{ id: 'swift', name: 'Swift', text: '', max: 1, automation: make('/t') }] }] }] } as unknown as Automation }];
      c.companion = { training: [{ id: 'swift' }] } as unknown as CharacterSheet['companion'];
      c.effects.push({ id: 'wild', name: 'Wild Form', kind: 'buff', until: 'manual', sourceActorId: 'druid-1',
        features: [{ source: 'Form', name: 'Thick Fur', text: '', automation: make('/e') }] } as unknown as ActiveEffect);
      setDisabledCopycatSources(disabled ? ['druid-1'] : []);
      expect(syncAutomationState(c)).toBeUndefined();
      return { evasion: derivedStats(c).evasion, rows: statBreakdown(c).evasion, problems: statProblems(c, 'evasion') };
    };
    // The values the v1 modifiers produced.
    expect(run(false)).toEqual({ evasion: 12, rows: [{ label: 'Base', value: 8 }, { label: 'Swift', value: 2 }, { label: 'Thick Fur', value: 2 }],
      problems: [] });
    expect(run(true)).toEqual({ evasion: 10, rows: [{ label: 'Base', value: 8 }, { label: 'Swift', value: 2 }], problems: [] });
  });

  it('ignores a passive Hope grant, as documented: v1 has no Hope maximum modifier', () => {
    const c = emptyCharacter('Hope');
    v2Feature(c, 'Bright', [passive('h', [{ type: 'grant', stat: 'hope', amount: 2, lifetime: 'source' }])]);
    expect(syncAutomationState(c)).toBeUndefined();
    const before = structuredClone(c.hope);
    syncDerived(c);
    expect(c.hope).toEqual(before);
    expect(statProblems(c, 'evasion', 'armorScore', 'hpSlots', 'stressSlots', 'proficiency')).toEqual([]);
  });

  it('reports a v2 replacement weapon carried on an effect instead of applying it silently', () => {
    const c = emptyCharacter('Swap');
    c.evasion = 8;
    const automation = convertV1Automation({ modifiers: [{ stat: 'evasion', value: 3 }] }, 'weapons', '/w') as unknown as Automation;
    c.effects.push({ id: 'form', name: 'Form', kind: 'buff', until: 'manual', weapon: { name: 'Claws', slot: 'Primary', damageType: 'phys',
      trait: 'Strength', range: 'Melee', damage: 'd8', hands: 1, tier: 1, automation } } as unknown as ActiveEffect);
    expect(syncAutomationState(c)).toBeUndefined();
    expect(derivedStats(c).evasion).toBe(8);
    expect(statProblems(c, 'evasion')).toEqual([{ label: 'Claws', value: 0,
      problem: expect.stringMatching(/replacement weapon granted by an effect/) }]);
  });
});
