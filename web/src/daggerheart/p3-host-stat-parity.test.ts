// P3: browser/host parity of the stat totals the Online Play host computes (CharacterSheetRules: trait totals,
// Spellcast, Proficiency and loadout capacity) for v1-only, all-v2 and mixed sheets converted with convert-v1.ts.
// The shared fixture src/test/resources/daggerheart/automation-v2/host-stat-parity.json holds each case's saved sheet
// and the browser's totals and problem rows; CharacterSheetRulesParityTest asserts the same file on the host.
//
// Regenerate after a deliberate change: P3_FIXTURE_OUT=<file> npx vitest run src/daggerheart/p3-host-stat-parity.test.ts
// The generator keeps each case's reviewed `host` block (host-only outcomes) from the checked-in file by case name.
import { readFileSync, writeFileSync } from 'node:fs';
import { afterEach, describe, expect, it } from 'vitest';
import { convertV1Automation } from '../automation-v2/convert-v1';
import type { Category, Rule } from '../automation-v2/schema';
import { syncAutomationState } from './automation-state';
import { setDisabledCopycatSources } from './copycat';
import { emptyCharacter, TRAIT_ORDER, type CharacterSheet, type DomainCard } from './data';
import { deathrunProficiency, derivedStat, setGmFear, statProblems, traitTotal, type ActiveEffect, type Automation } from './engine';

const FIXTURE = new URL('../../../src/test/resources/daggerheart/automation-v2/host-stat-parity.json', import.meta.url);

afterEach(() => { setGmFear(0); setDisabledCopycatSources([]); });

type Row = { name: string; automation?: unknown; modifiers?: unknown };

/**
 * A v1 source of the fixture sheet. `hostV1` names why the host's v1 rules (unchanged by P3) differ from the browser's
 * for this source while it stays v1; converted to v2 it matches. See the P3 report for the full list.
 */
interface SourceRef { id: string; category: Category; row: (c: CharacterSheet) => Row | undefined; effect?: boolean; hostV1?: string }

const SOURCES: SourceRef[] = [
  { id: 'feature', category: 'classes', row: c => c.features[0] },
  { id: 'hope', category: 'classes', row: c => c.features[1], hostV1: 'hopeMin and requiresArmor gates' },
  { id: 'formula', category: 'classes', row: c => c.features[2], hostV1: '@total_* values and min/max' },
  { id: 'heritage', category: 'ancestries', row: c => c.heritage[0] },
  { id: 'card', category: 'domain-cards', row: c => c.loadout[0], hostV1: 'conditional loadoutMax in the capacity check' },
  { id: 'armor', category: 'armor', row: c => c.activeArmor ?? undefined },
  { id: 'weapon', category: 'weapons', row: c => c.activeWeapons[0], hostV1: 'traitValue min/max' },
  { id: 'item', category: 'items', row: c => c.inventory[0], hostV1: 'marked HP/Stress values' },
  { id: 'empty-item', category: 'items', row: c => c.inventory[1] },
  { id: 'vault', category: 'domain-cards', row: c => c.vault[0] },
  { id: 'carried', category: 'weapons', row: c => c.carriedWeapons[0] },
  { id: 'training', category: 'classes', row: c => companionOptions(c)[0], hostV1: 'companion training features' },
  { id: 'rage', category: 'classes', row: c => c.effects.find(e => e.name === 'Rage'), effect: true, hostV1: 'armorFull gate' },
  { id: 'ward', category: 'classes', row: c => c.effects.find(e => e.name === 'Ward'), effect: true },
  { id: 'blessed', category: 'classes', row: c => c.effects.find(e => e.name === 'Blessing')?.features?.[0] },
  { id: 'borrowed', category: 'domain-cards', row: c => c.loadout.find(card => card.name === 'Copycat')?.borrowedCard?.card },
];

function companionOptions(c: CharacterSheet): Row[] {
  return ((c.features[3]?.automation as { companion?: { options: Row[] } } | undefined)?.companion?.options) ?? [];
}

function card(name: string, domain: string, automation?: Automation): DomainCard {
  return { level: 1, domain, type: 'Ability', name, text: '', recall: 0, ...(automation ? { automation } : {}) };
}

interface Scenario { hope: number; hpMarked: number; stressMarked: number; armorMarked: number; rage: boolean; blades: number;
  armor: boolean; level: number; fear: number; allyDisabled: boolean }

/** Sources whose v1 host reading is unchanged by P3 but which only count in the browser when their actor is enabled. */
const DISABLED_DIVERGENT = ['blessed', 'borrowed'];

function v1Sheet(s: Scenario): CharacterSheet {
  const c = emptyCharacter('Parity');
  c.className = 'Ranger';
  c.subclass = 'Beastbound';
  c.ancestry = 'Elf';
  c.community = 'Wildborne';
  c.level = s.level;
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
    // Task R2: the evasion, armorScore and threshold modifiers feed the browser's derived values the host now computes.
    { source: 'Class', name: 'Steady Footing', text: '', automation: {
      modifiers: [{ stat: 'trait.Agility', value: 1 }, { stat: 'proficiency', value: '@tier' }, { stat: 'loadoutMax', value: 1 },
        { stat: 'evasion', value: 1 }],
    } },
    { source: 'Class', name: 'Hopeful', text: '', automation: {
      conditionalModifiers: [{ stat: 'traits', value: 1, hopeMin: 3 }, { stat: 'trait.Strength', value: '@tier', requiresArmor: true },
        { stat: 'thresholds', value: 1, hopeMin: 3 }, { stat: 'armorScore', value: 1, requiresArmor: true }],
    } },
    { source: 'Subclass', name: 'Reckoning', text: '', automation: {
      modifiers: [{ stat: 'trait.Presence', value: '@total_knowledge' }, { stat: 'trait.Instinct', value: '@hope', max: 2 },
        { stat: 'severeThreshold', value: '@armor_score', max: 3 }],
    } },
    { source: 'Subclass', name: 'Companion', text: '', automation: { companion: {
      evasion: 10, stress: 2, maxStress: 6, damage: 'd6', range: 'Melee', dice: ['d6', 'd8'], ranges: ['Melee'],
      options: [
        { id: 'keen', name: 'Keen Senses', text: '', max: 1, automation: { modifiers: [{ stat: 'trait.Instinct', value: 1 },
          { stat: 'evasion', value: 2 }] } },
        { id: 'loyal', name: 'Loyal', text: '', max: 1, automation: { modifiers: [{ stat: 'proficiency', value: 5 }] } },
      ] } } as unknown as Automation },
  ];
  c.companion = { name: 'Fang', animal: 'Wolf', attack: 'Bite', damageType: 'phys', experiences: ['', ''], experienceStats: [],
    training: [{ id: 'keen' }], stress: { slots: 6, total: 6, on: 0 }, evasion: 10, damage: 'd6', range: 'Melee' } as unknown as CharacterSheet['companion'];
  c.heritage = [{ source: 'Ancestry', name: 'Quick Reactions', text: '', automation: {
    modifiers: [{ stat: 'trait.Finesse', value: '@level', divisor: 3, round: 'up' }],
  } }];
  c.loadout = [
    card('Battle Focus', 'Blade', { conditionalModifiers: [{ stat: 'proficiency', value: 1, requiresEffect: 'Rage' },
      { stat: 'trait.Strength', value: 1, loadoutDomain: { domain: 'blade', min: 2 } },
      { stat: 'loadoutMax', value: 1, loadoutDomain: { domain: 'blade', min: 2 } }] }),
    ...Array.from({ length: s.blades }, (_, i) => card(`Blade ${i + 1}`, 'Blade')),
    // An unconverted (task L) unarmored base: the host's Armor Score and thresholds read it without armor, as the browser does.
    card('Bare Guard', 'Valor', { unarmoredBase: { score: 2, trait: 'Strength',
      thresholdsByTier: { 1: [5, 10], 2: [6, 12], 3: [7, 14], 4: [8, 16] } } } as unknown as Automation),
    { ...card('Copycat', 'Midnight'), borrowedCard: { sourceActorId: 'ally', level: 1,
      card: card('Mirror Image', 'Grace', { modifiers: [{ stat: 'trait.Knowledge', value: 1 }] }) } } as unknown as DomainCard,
  ];
  c.vault = [card('Stored Power', 'Bone', { modifiers: [{ stat: 'traits', value: 10 }] })];
  if (s.armor) c.activeArmor = { name: 'Chain Mail', score: 4, major: 7, severe: 15, tier: 1,
    automation: { modifiers: [{ stat: 'trait.Agility', value: -1 }, { stat: 'loadoutMax', value: '@tier' }] } };
  c.armorTrack = { slots: s.armor ? 5 : 0, total: 12, on: Math.min(s.armorMarked, s.armor ? 5 : 0) };
  c.activeWeapons = [{ name: 'Rapier', slot: 'Primary', damageType: 'phys', trait: 'Presence', range: 'Melee', damage: 'd8',
    hands: 1, tier: 1, feature: { name: 'Quick', text: '' },
    automation: { modifiers: [{ stat: 'proficiency', traitValue: 'Agility', divisor: 2, min: 1, max: 1 },
      { stat: 'majorThreshold', traitValue: 'Strength', min: 1, max: 2 }] } }];
  c.carriedWeapons = [{ name: 'Spare Blade', slot: 'Primary', damageType: 'phys', trait: 'Agility', range: 'Melee', damage: 'd6',
    hands: 1, tier: 1, automation: { modifiers: [{ stat: 'traits', value: 10 }] } }];
  c.inventory = [
    { name: 'Charm', note: '', type: 'gear', qty: 1, automation: { modifiers: [{ stat: 'trait.Presence', markedHpDivisor: 2 },
      { stat: 'trait.Strength', markedStressMultiplier: 1 }, { stat: 'evasion', markedHpMultiplier: 1 }] } },
    { name: 'Spent Charm', note: '', type: 'gear', qty: 0, automation: { modifiers: [{ stat: 'proficiency', value: 10 }] } },
  ] as CharacterSheet['inventory'];
  if (s.rage) c.effects.push({ id: 'rage-1', name: 'Rage', kind: 'buff', until: 'scene',
    modifiers: [{ stat: 'trait.Strength', value: 2 }, { stat: 'traits', value: 1, armorFull: true },
      { stat: 'evasion', value: 1, armorFull: true }] } as ActiveEffect);
  c.effects.push({ id: 'ward-1', name: 'Ward', kind: 'buff', until: 'manual',
    modifiers: [{ stat: 'loadoutMax', value: 1 }, { stat: 'trait.Instinct', value: '@fear', divisor: 4 },
      { stat: 'majorThreshold', value: '@hope' }] } as ActiveEffect);
  c.effects.push({ id: 'bless-1', name: 'Blessing', kind: 'buff', until: 'scene', sourceActorId: 'ally',
    features: [{ source: 'Effect', name: 'Blessed', text: '', automation: { modifiers: [{ stat: 'proficiency', value: 1 },
      { stat: 'trait.Presence', value: 1 }] } }] } as ActiveEffect);
  return c;
}

/** Converts the chosen sources of a sheet to v2 with the v1 converter, then assigns instance IDs and state. */
function withV2(c: CharacterSheet, convert: ReadonlySet<string>): CharacterSheet {
  for (const ref of SOURCES) {
    if (!convert.has(ref.id)) continue;
    const row = ref.row(c);
    if (!row) continue;
    if (ref.effect) {
      row.automation = convertV1Automation({ modifiers: row.modifiers }, ref.category, `/effects/${ref.id}`);
      delete row.modifiers;
    } else {
      row.automation = convertV1Automation(row.automation, ref.category, `/${ref.id}`);
    }
  }
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const PROBLEM_GROUPS: ReadonlyArray<readonly string[]> = [
  ...TRAIT_ORDER.map(name => [`trait.${name}`, 'traits']), ['proficiency'], ['loadoutMax'],
];

interface Outcome {
  traits: Record<string, number>;
  spellcast: number;
  proficiency: number;
  loadoutMax: number;
  problems: Record<string, Array<{ label: string; problem: string }>>;
  /**
   * Task R2: Evasion, Armor Score and the thresholds (derivedStat 'evasion', 'armorSlots', 'major', 'severe'), which the host
   * computes with the browser's rules (BrowserStatRules) so v2 expressions can read them. A case's `host` block never
   * replaces these: they are always the browser's values.
   */
  derived: { evasion: number; armorScore: number; majorThreshold: number; severeThreshold: number };
}

interface Case {
  name: string;
  fear: number;
  disabledActors: string[];
  /** Converted sources (scenario cases). */
  v2?: string[];
  /** Why the host's unchanged v1 rules differ from the browser for this case's v1 sources; such cases carry `host`. */
  hostV1Divergence?: string[];
  /** Why the host differs by design (expressions outside the host subset); such cases carry `host`. */
  hostOnly?: string;
  sheet: CharacterSheet;
  expect: Outcome;
  /** Reviewed host outcome where it differs from the browser (see the two fields above). */
  host?: Outcome;
}

/** The browser's totals for the values the host computes, each in its own derived-value scope as the sheet reads them. */
function browserOutcome(c: CharacterSheet): Outcome {
  const spellcast = c.traits.find(t => t.spellcast)?.name;
  const problems: Outcome['problems'] = {};
  for (const group of PROBLEM_GROUPS) {
    const rows = statProblems(c, ...group).map(({ label, problem }) => ({ label, problem: problem! }));
    if (rows.length) problems[[...group].sort().join(',')] = rows;
  }
  return {
    traits: Object.fromEntries(TRAIT_ORDER.map(name => [name, traitTotal(c, name)])),
    spellcast: spellcast ? traitTotal(c, spellcast) : 0,
    proficiency: deathrunProficiency(c, 1),
    loadoutMax: derivedStat(c, 'loadoutMax'),
    problems,
    derived: { evasion: derivedStat(c, 'evasion'), armorScore: derivedStat(c, 'armorSlots'),
      majorThreshold: derivedStat(c, 'major'), severeThreshold: derivedStat(c, 'severe') },
  };
}

function scenarioCase(name: string, s: Scenario, convert: readonly string[]): Omit<Case, 'expect'> {
  const set = new Set(convert);
  const sheet = withV2(v1Sheet(s), set);
  const divergence = SOURCES.filter(ref => !set.has(ref.id) && ref.hostV1).map(ref => `${ref.id}: ${ref.hostV1}`);
  if (s.allyDisabled)
    divergence.push(...DISABLED_DIVERGENT.filter(id => !set.has(id)).map(id => `${id}: v1 host reads ignore disabled source actors`));
  return { name, fear: s.fear, disabledActors: s.allyDisabled ? ['ally'] : [], v2: [...convert], sheet,
    ...divergence.length && { hostV1Divergence: divergence } };
}

const SCENARIOS: Array<[string, Scenario]> = [
  ['quiet', { hope: 1, hpMarked: 0, stressMarked: 0, armorMarked: 0, rage: false, blades: 0, armor: true, level: 1, fear: 0, allyDisabled: false }],
  ['raging', { hope: 3, hpMarked: 3, stressMarked: 2, armorMarked: 5, rage: true, blades: 1, armor: true, level: 4, fear: 7, allyDisabled: false }],
  ['unarmored', { hope: 6, hpMarked: 5, stressMarked: 6, armorMarked: 2, rage: true, blades: 3, armor: false, level: 8, fear: 12, allyDisabled: false }],
  ['ally-disabled', { hope: 2, hpMarked: 1, stressMarked: 1, armorMarked: 5, rage: true, blades: 2, armor: true, level: 6, fear: 3, allyDisabled: true }],
];

const ALL = SOURCES.map(ref => ref.id);
const SUBSETS: Array<[string, readonly string[]]> = [
  ['v1-only', []],
  ['all-v2', ALL],
  ['host-divergent sources as v2', [...SOURCES.filter(ref => ref.hostV1).map(ref => ref.id), ...DISABLED_DIVERGENT]],
  ['host-safe sources as v2', SOURCES.filter(ref => !ref.hostV1 && !DISABLED_DIVERGENT.includes(ref.id)).map(ref => ref.id)],
  ['even sources as v2', ALL.filter((_, i) => i % 2 === 0)],
];

/** A minimal v1 sheet plus authored v2 sources, for the problem cases. */
function problemSheet(rules: Record<string, Rule[]>, edit?: (c: CharacterSheet) => void): CharacterSheet {
  const c = emptyCharacter('Problems');
  c.className = 'Wizard';
  c.level = 3;
  c.proficiency.on = 1;
  c.traits.find(t => t.name === 'Agility')!.mod = 1;
  c.traits.find(t => t.name === 'Knowledge')!.mod = 2;
  c.traits.find(t => t.name === 'Knowledge')!.spellcast = true;
  c.features = [{ source: 'Class', name: 'Plain', text: '', automation: { modifiers: [{ stat: 'trait.Agility', value: 1 }] } }];
  for (const [name, list] of Object.entries(rules))
    c.features.push({ source: 'Class', name, text: '', automation: { rules: list } as unknown as Automation });
  edit?.(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const modify = (stat: string, expr: string, condition?: string): Rule =>
  ({ id: `m-${stat.replace('.', '-')}`, trigger: { type: 'passive' }, ...condition && { condition: { expr: condition } },
    steps: [{ type: 'modify', stat, value: { expr } }] } as unknown as Rule);

function problemCases(): Array<Omit<Case, 'expect'>> {
  const base = { fear: 2, disabledActors: [] as string[] };
  return [
    // Task R2: track() handles and actor.stats.evasion are evaluated on the host (they were outside the P3 host subset).
    { ...base, name: 'host subset: track() handles', sheet: problemSheet({ Tracker: [modify('trait.Agility', 'track("hope") != track("stress") ? 1 : 0')] }) },
    { ...base, name: 'host subset: actor.stats.evasion', sheet: problemSheet({ Nimble: [modify('proficiency', 'actor.stats.evasion > 0 ? 1 : 0')] }) },
    { ...base, name: 'problem: non-integer value', sheet: problemSheet({ Half: [modify('proficiency', '3 / 2')] }) },
    { ...base, name: 'problem: modifier reads its own total', sheet: problemSheet({ Loop: [modify('trait.Agility', 'actor.stats.traits.Agility')] }) },
    { ...base, name: 'problem: cycle across two stats', sheet: problemSheet({
      Mind: [modify('proficiency', 'actor.stats.traits.Agility > 0 ? 1 : 0')],
      Body: [modify('trait.Agility', 'actor.stats.proficiency')],
    }) },
    { ...base, name: 'problem: all-traits modifier reads one trait', sheet: problemSheet({ Echo: [modify('traits', 'actor.stats.spellcast')] }) },
    { ...base, name: 'cross-stat: trait reads Proficiency and spellcast', sheet: problemSheet({
      Study: [modify('trait.Presence', 'actor.stats.proficiency + actor.stats.spellcast')],
      Drill: [modify('proficiency', 'actor.level > 2 ? 1 : 0', 'actor.tier >= 2')],
    }) },
    { ...base, name: 'problem: invalid v2 automation', sheet: problemSheet({ Broken: [
      { id: 'bad', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'trait.Agility', value: 1, extra: true }] } as unknown as Rule] }) },
    { ...base, name: 'problem: saved automation state is invalid', sheet: (() => {
      const c = problemSheet({ Fine: [modify('proficiency', '1')] });
      c.automationState = { version: 1, sources: { 'feat-99': { source: { kind: 'wizard', name: 'x' } } } } as never;
      return c;
    })() },
    { ...base, name: 'problem: v2 source without an instance ID', sheet: (() => {
      const c = problemSheet({ Fresh: [modify('proficiency', '1')] });
      delete (c.features[1] as { instanceId?: string }).instanceId;
      return c;
    })() },
    { ...base, name: 'problem: v2 replacement weapon carried on an effect', sheet: problemSheet({}, c => {
      c.effects.push({ id: 'form-1', name: 'Beast Form', kind: 'buff', until: 'manual', weapon: { name: 'Claws', slot: 'Primary',
        damageType: 'phys', trait: 'Strength', range: 'Melee', damage: 'd8', hands: 1, tier: 1,
        automation: { rules: [modify('proficiency', '1')] } } } as unknown as ActiveEffect);
    }) },
    { ...base, name: 'resources, state, gm and character roots', fear: 5, sheet: problemSheet({ Stock: [
      { id: 'decl', trigger: { type: 'passive' }, steps: [{ type: 'resource', id: 'charge', label: 'Charge', initial: 3, max: { expr: 'actor.level' } },
        { type: 'state', id: 'mark', valueType: 'number', initial: 4 }] },
      modify('proficiency', 'resources.charge + state.mark + gm.fear'),
      modify('loadoutMax', 'contains(character.ancestries, "Elf") ? 2 : -1'),
    ] as unknown as Rule[] }, c => { c.ancestry = 'Elf / Human'; }) },
    { ...base, name: 'saved resource and state values', sheet: (() => {
      const c = problemSheet({ Stock: [
        { id: 'decl', trigger: { type: 'passive' }, steps: [{ type: 'resource', id: 'charge', label: 'Charge', initial: 3 },
          { type: 'state', id: 'mark', valueType: 'number', initial: 4 }] },
        modify('proficiency', 'resources.charge * 10 + state.mark'),
      ] as unknown as Rule[] });
      const key = (c.features[1] as { instanceId: string }).instanceId;
      const state = (c.automationState ?? { version: 1, sources: {} }) as unknown as { sources: Record<string, Record<string, unknown>> };
      state.sources[key] = { source: { kind: 'feature', name: 'Stock' }, ...state.sources[key], resources: { charge: 1 }, state: { mark: 2 } };
      c.automationState = state as never;
      return c;
    })() },
    { ...base, name: 'branch, let and forEach steps', sheet: problemSheet({ Flow: [{ id: 'flow', trigger: { type: 'passive' }, steps: [
      { type: 'let', value: { expr: 'actor.base.traits.Knowledge' }, as: 'k' },
      { type: 'let', value: [1, 2, 3], as: 'list' },
      { type: 'branch', condition: { expr: 'results.k >= 2' }, then: [{ type: 'modify', stat: 'trait.Agility', value: { expr: 'results.k' } }],
        else: [{ type: 'modify', stat: 'trait.Agility', value: -5 }] },
      { type: 'forEach', collection: { expr: 'results.list' }, item: 'n', maxIterations: 3, steps: [{ type: 'modify', stat: 'loadoutMax', value: { expr: 'locals.n' } }] },
    ] } as unknown as Rule] }) },
    // Task N1: shared pools, pool bindings and the ownerless core tracks, read by passive modifiers.
    { ...base, name: 'pools: a binding reads the shared pool and scars are a core track', sheet: problemSheet({
      Patron: [{ id: 'decl', trigger: { type: 'passive' }, steps: [{ type: 'resource', id: 'favor', label: 'Favor', initial: 3, pool: 'favor' }] }] as unknown as Rule[],
      Bane: [{ id: 'decl', trigger: { type: 'passive' }, steps: [{ type: 'bindPool', id: 'patron', pool: 'favor', access: 'read' }] },
        modify('proficiency', 'resources.patron'),
        modify('trait.Agility', 'actor.tracks.scars.marked * 10 + actor.tracks.permanentHp.available')] as unknown as Rule[],
    }, c => { c.resources = { favor: 2 }; c.scars = 1; c.hope.total = 6; c.hp = { slots: 6, total: 12, on: 3 }; c.permanentHp = 2;
      // A borrowed card binds within its own pool namespace, so it cannot reach the character's pool.
      c.loadout = [{ ...card('Copycat', 'Midnight'), borrowedCard: { sourceActorId: 'ally', level: 1,
        card: card('Mirror Image', 'Grace', { rules: [
          { id: 'decl', trigger: { type: 'passive' }, steps: [{ type: 'bindPool', id: 'patron', pool: 'favor', access: 'read' }] },
          modify('trait.Knowledge', 'resources.patron')] } as unknown as Automation) } } as unknown as DomainCard]; }) },
    { ...base, name: 'pools: two sources share one pool', sheet: problemSheet({
      First: [{ id: 'decl', trigger: { type: 'passive' }, steps: [{ type: 'resource', id: 'favor', label: 'Favor', initial: 3, pool: 'favor' }] },
        modify('proficiency', 'resources.favor')] as unknown as Rule[],
      Second: [{ id: 'decl', trigger: { type: 'passive' }, steps: [{ type: 'resource', id: 'tokens', label: 'Tokens', initial: 1, pool: 'favor' }] },
        modify('proficiency', 'resources.tokens')] as unknown as Rule[],
    }) },
    { ...base, name: 'pools: a binding without a sharing source', sheet: problemSheet({
      Bane: [{ id: 'decl', trigger: { type: 'passive' }, steps: [{ type: 'bindPool', id: 'patron', pool: 'favor', access: 'write' }] },
        modify('proficiency', 'resources.patron')] as unknown as Rule[],
    }) },
    { ...base, name: 'pools: an unequipped sharing source keeps the value a binder reads', sheet: problemSheet({
      Bane: [{ id: 'decl', trigger: { type: 'passive' }, steps: [{ type: 'bindPool', id: 'patron', pool: 'favor', access: 'read' },
        { type: 'bindPool', id: 'spare', pool: 'spare', access: 'read' }] },
        modify('proficiency', 'resources.patron'), modify('loadoutMax', 'resources.spare')] as unknown as Rule[],
    }, c => {
      c.resources = { favor: 2 };
      c.vault = [card('Favor Card', 'Dread', { rules: [{ id: 'decl', trigger: { type: 'passive' }, steps: [
        { type: 'resource', id: 'favor', label: 'Favor', initial: 3, pool: 'favor' },
        { type: 'resource', id: 'spare', label: 'Spare', initial: 3, pool: 'spare' }] }] } as unknown as Automation)];
    }) },
    { ...base, name: 'pools: v1 resource order picks the defining source, and owned card spells define nothing', sheet: problemSheet({
      Warden: [{ id: 'decl', trigger: { type: 'passive' }, steps: [{ type: 'resource', id: 'ward', label: 'Ward', initial: 1, pool: 'ward' }] }] as unknown as Rule[],
      Reader: [{ id: 'decl', trigger: { type: 'passive' }, steps: [{ type: 'bindPool', id: 'ward', pool: 'ward', access: 'read' },
        { type: 'bindPool', id: 'glyphs', pool: 'glyphs', access: 'read' }] },
        modify('proficiency', 'resources.ward'), modify('loadoutMax', 'resources.glyphs')] as unknown as Rule[],
    }, c => {
      c.activeArmor = { name: 'Warded Mail', score: 4, major: 7, severe: 15, tier: 1, automation: { rules: [{ id: 'decl',
        trigger: { type: 'passive' }, steps: [{ type: 'resource', id: 'ward', label: 'Ward', initial: 5, pool: 'ward' }] }] } as unknown as Automation };
      c.loadout = [{ ...card('Grimoire', 'Codex'), type: 'Grimoire', spells: [{ name: 'Glyph', text: '', automation: { rules: [{ id: 'decl',
        trigger: { type: 'passive' }, steps: [{ type: 'resource', id: 'glyphs', label: 'Glyphs', initial: 2, pool: 'glyphs' }] }] } }] } as unknown as DomainCard];
    }) },
    { ...base, name: 'pools: a legacy pool value that cannot migrate', sheet: problemSheet({
      Patron: [{ id: 'decl', trigger: { type: 'passive' }, steps: [{ type: 'resource', id: 'favor', label: 'Favor', initial: 3, pool: 'favor' }] },
        modify('loadoutMax', 'resources.favor')] as unknown as Rule[],
    }, c => { c.resources = { favor: 'lots' as unknown as number }; }) },
    { ...base, name: 'disabled actor: v2 effect feature and borrowed card do not count', disabledActors: ['ally'], sheet: problemSheet({}, c => {
      c.effects.push({ id: 'gift-1', name: 'Gift', kind: 'buff', until: 'scene', sourceActorId: 'ally',
        features: [{ source: 'Effect', name: 'Gifted', text: '', automation: { rules: [modify('proficiency', '3')] } }] } as unknown as ActiveEffect);
      c.effects.push({ id: 'own-1', name: 'Own Gift', kind: 'buff', until: 'scene', sourceActorId: 'friend',
        features: [{ source: 'Effect', name: 'Self Gifted', text: '', automation: { rules: [modify('proficiency', '1')] } }] } as unknown as ActiveEffect);
      c.loadout = [{ ...card('Copycat', 'Midnight'), borrowedCard: { sourceActorId: 'ally', level: 1,
        card: card('Mirror Image', 'Grace', { rules: [modify('trait.Knowledge', '4')] } as unknown as Automation) } } as unknown as DomainCard];
    }) },
  ];
}

function buildCases(): Case[] {
  const cases: Array<Omit<Case, 'expect'>> = [];
  for (const [scenario, s] of SCENARIOS) for (const [subset, convert] of SUBSETS) cases.push(scenarioCase(`${scenario} / ${subset}`, s, convert));
  cases.push(...problemCases());
  return cases.map(item => {
    setGmFear(item.fear);
    setDisabledCopycatSources(item.disabledActors);
    const sheet = JSON.parse(JSON.stringify(item.sheet)) as CharacterSheet;
    return { ...item, sheet, expect: browserOutcome(sheet) };
  });
}

interface Fixture { description: string; cases: Case[] }

function readFixture(): Fixture {
  return JSON.parse(readFileSync(FIXTURE, 'utf8')) as Fixture;
}

describe('P3 host stat parity fixture', () => {
  it('is up to date with the browser (sheets, totals and problem rows)', () => {
    const built = buildCases();
    const out = process.env.P3_FIXTURE_OUT;
    if (out) {
      let previous: Case[] = [];
      try { previous = readFixture().cases; } catch { /* first generation */ }
      const host = new Map(previous.filter(item => item.host).map(item => [item.name, item.host]));
      const fixture: Fixture = {
        description: 'P3 browser/host stat parity. expect: browser totals (engine.ts traitTotal, deathrunProficiency(c, 1), '
          + "derivedStat(c, 'loadoutMax')) and statProblems rows per stat group, plus derived: Evasion, Armor Score and thresholds "
          + '(task R2; the host always matches these). host: reviewed host outcome of the other values where it differs, '
          + 'only for cases with hostV1Divergence (host v1 rules unchanged by P3) or hostOnly (outside the host subset).',
        cases: built.map(item => ({ ...item, ...host.has(item.name) && (item.hostV1Divergence || item.hostOnly) && { host: host.get(item.name) } })),
      };
      writeFileSync(out, `${JSON.stringify(fixture, null, 2)}\n`);
    }
    const fixture = readFixture();
    expect(fixture.cases.map(({ host: _host, ...item }) => item)).toEqual(JSON.parse(JSON.stringify(built)));
  });

  it('gives the expected totals and problem rows for every saved fixture sheet', () => {
    const { cases } = readFixture();
    expect(cases.length).toBeGreaterThanOrEqual(30);
    for (const item of cases) {
      setGmFear(item.fear);
      setDisabledCopycatSources(item.disabledActors);
      expect(browserOutcome(item.sheet), item.name).toEqual(item.expect);
      if (item.host) expect(item.hostV1Divergence ?? item.hostOnly, `${item.name} has a host block without a reason`).toBeTruthy();
    }
  });

  it('covers the gates and problem kinds it claims to', () => {
    const { cases } = readFixture();
    const byName = new Map(cases.map(item => [item.name, item]));
    const v1 = byName.get('raging / v1-only')!.expect;
    const v2 = byName.get('raging / all-v2')!.expect;
    expect(v2).toEqual(v1);
    // Rage gates proficiency (requiresEffect); Hope 3 (hopeMin) and full armor (armorFull) add to every trait.
    const quiet = byName.get('quiet / all-v2')!.expect;
    expect(v2.proficiency).toBeGreaterThan(quiet.proficiency);
    expect(byName.get('ally-disabled / all-v2')!.expect.traits.Knowledge)
      .toBe(byName.get('ally-disabled / v1-only')!.expect.traits.Knowledge);
    const problems = (name: string) => [...new Set(Object.values(byName.get(name)!.expect.problems).flat().map(row => row.problem))];
    expect(problems('problem: non-integer value')).toEqual([expect.stringContaining('must be a whole number, got 1.5')]);
    expect(problems('problem: modifier reads its own total')).toEqual([expect.stringContaining('depends on its own total')]);
    expect(problems('problem: cycle across two stats').length).toBeGreaterThan(0);
    expect(problems('problem: invalid v2 automation')).toEqual([expect.stringContaining('Invalid v2 automation')]);
    expect(problems('problem: saved automation state is invalid')).toEqual([expect.stringContaining('Saved automation state is invalid')]);
    expect(problems('problem: v2 source without an instance ID')).toEqual([expect.stringContaining('no instance ID')]);
    expect(problems('problem: v2 replacement weapon carried on an effect')).toEqual([expect.stringContaining('replacement weapon')]);
    // Task R2: the former host-only cases match the browser, and the derived values exercise their gates and the unarmored base.
    expect(byName.get('host subset: track() handles')!.host).toBeUndefined();
    expect(byName.get('host subset: actor.stats.evasion')!.host).toBeUndefined();
    expect(v2.derived.evasion).toBeGreaterThan(quiet.derived.evasion);
    expect(byName.get('unarmored / v1-only')!.expect.derived.armorScore).toBeGreaterThan(0);
    expect(byName.get('unarmored / v1-only')!.expect.derived).toEqual(byName.get('unarmored / all-v2')!.expect.derived);
    const disabled = byName.get('disabled actor: v2 effect feature and borrowed card do not count')!.expect;
    expect(disabled.proficiency).toBe(1 + 1);
    expect(disabled.traits.Knowledge).toBe(2);
  });
});
