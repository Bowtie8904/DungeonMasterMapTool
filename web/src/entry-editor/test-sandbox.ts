// The setup of the "Test it" sandbox (docs/CATALOG_EDITOR.md, "Test it"): the catalogs a sample character is built from, the GM's
// settings, and the sandbox itself. The working copy of the entry, unsaved edits included, is loaded the way the app loads a served
// catalog (`loadCompendiumFile`) and put on a sample character built from the real catalogs (`applyTestingBuild`, then placed where
// the entry belongs: a card in the loadout, a weapon or armor equipped, an item in the inventory, or the class, subclass, ancestry,
// community or transformation the character is built with). `sandboxContext` gives the runtime context the sheet would build.

import { loadCompendiumFile } from '../daggerheart/catalog-loader';
import {
  armorFrom, addToSheet, cardFrom, weaponFrom, type CompendiumEntry, type CompendiumFile,
} from '../daggerheart/compendium';
import { emptyCharacter, tierOf, type CharacterSheet, type Weapon } from '../daggerheart/data';
import { sourceInstances as sheetInstances, syncAutomationState } from '../daggerheart/automation-state';
import { syncDerived } from '../daggerheart/engine';
import { applyTestingBuild } from '../daggerheart/testing';
import { ancestryFeatureChoices, classEntries, findClass, subclassesOf, type RulesData } from '../daggerheart/rules';
import { canCastDomain, catalogFormSteps, domainCastBlocker } from '../daggerheart/druid';
import { deathActionBlocker } from '../daggerheart/death';
import { requestedRollTrait, sourceLabels, rollOptionTag } from '../daggerheart/sheet/automation-context';
import { sheetActor, sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { isObject } from '../core/util/json';
import {
  cryptoDie, dieByDie, type Interactions, type RuntimeContext, type RuntimeSource, type WorkflowState,
} from '../automation/runtime';
import { randomId } from '../random-id';
import type { EditorHttp } from './host-api';
import { TEST_WORDS, words, type SituationId } from './editor-words';
import { allyOf, SAMPLE_CHARACTERS, SAMPLE_IDS, SAMPLE_SETUP, stageForLevel, type SampleCharacter } from './test-samples';

// ------------------------------------------------------------------------------------------------------------ catalogs

/** The categories a sample character is built from (transformations are optional in a data folder). */
const CATALOG_CATEGORIES = ['classes', 'ancestries', 'communities', 'weapons', 'armor', 'consumables', 'domain-cards', 'items',
  'transformations'] as const;

export interface TestCatalogs {
  data: RulesData;
  /** The served category files, loaded as the app loads them. */
  files: Record<string, CompendiumFile>;
}

/** Loads the catalogs a sample character is built from, through the editor's own requests (reads only). */
export async function loadTestCatalogs(http: EditorHttp): Promise<TestCatalogs> {
  const files: Record<string, CompendiumFile> = {};
  await Promise.all(CATALOG_CATEGORIES.map(async category => {
    const result = await http('GET', `/api/compendium/${encodeURIComponent(category)}`);
    if (result.status !== 200) {
      if (category === 'transformations') { files[category] = { entries: [] } as unknown as CompendiumFile; return; }
      throw new Error(words(TEST_WORDS.catalogFailed, { status: result.status }));
    }
    files[category] = loadCompendiumFile(result.body, category).file;
  }));
  const entries = (category: string) => files[category]?.entries ?? [];
  return { files, data: {
    classes: entries('classes'), ancestries: entries('ancestries'), communities: entries('communities'), weapons: entries('weapons'),
    armor: entries('armor'), consumables: entries('consumables'), cards: entries('domain-cards'), items: entries('items'),
    transformations: entries('transformations'),
  } };
}

// ------------------------------------------------------------------------------------------------------------ settings

/** What the GM chose on the left of the tab. */
export interface TestSettings {
  sample: string;
  /** A class other than the sample's ('' keeps the sample's, or the class the entry needs). */
  className: string;
  level: number;
  hope: number;
  stress: number;
  hp: number;
  armorMarked: number;
  /** The equipped primary weapon by name ('' keeps the sample's). */
  weapon: string;
  fear: number;
  /** Fixed dice faces, used in order ("4 6"); after them dice are random. */
  dice: string;
  /** `auto`: every question gets its first answer; `ask`: the player's own dialogs ask. */
  answers: 'auto' | 'ask';
  /** The Difficulty of a test roll ('' unknown). */
  difficulty: string;
  situation: SituationId;
  /**
   * Who makes the roll in chat when the entry reacts to both the character's own rolls and other characters' rolls ("Who rolls").
   * '' is the default: the character itself, or the ally when the entry only reacts to other characters' rolls (`rollerOf`).
   */
  roller: '' | Roller;
}

/** Who makes a test roll: the sample character holding the entry, or its ally (`allyOf`). */
export type Roller = 'self' | 'ally';

export function defaultSettings(sample: SampleCharacter = SAMPLE_CHARACTERS[0]): TestSettings {
  return { sample: sample.id, className: '', level: sample.level, hope: SAMPLE_SETUP.hope, stress: SAMPLE_SETUP.stress,
    hp: SAMPLE_SETUP.hp, armorMarked: SAMPLE_SETUP.armorMarked, weapon: '', fear: SAMPLE_SETUP.fear, dice: '', answers: 'auto',
    difficulty: String(SAMPLE_SETUP.difficulty), situation: 'action', roller: '' };
}

export const sampleOf = (id: string): SampleCharacter => SAMPLE_CHARACTERS.find(item => item.id === id) ?? SAMPLE_CHARACTERS[0];

// ------------------------------------------------------------------------------------------------------------ the sandbox

/** One automation of the entry on the sample: the runtime source and where its automation lies in the entry. */
export interface OwnSource { source: RuntimeSource; pointer: string; name: string }

export interface Sandbox {
  catalogs: TestCatalogs;
  category: string;
  /** The working copy as the app loads it. */
  entry: CompendiumEntry;
  settings: TestSettings;
  /** The sample with the entry, and the same sample with the entry's automation left out (for before/after numbers). */
  character: CharacterSheet;
  without: CharacterSheet;
  /** Where the entry was put, in words. */
  placement: string;
  sources: RuntimeSource[];
  own: OwnSource[];
  /** Automations of the entry that cannot run, in words (and their technical reason). */
  problems: Array<{ text: string; technical: string }>;
  /** Parts of the entry that are not on the sample (a spell of another card, a class's Hope feature...). */
  missing: string[];
  /** What earlier runs of this test changed (the sandbox's own commit); undefined before the first run. */
  state?: WorkflowState;
  /** The ally whose rolls the entry's behaviours for other characters' rolls are tried on (another sample, without the entry). */
  ally: CharacterSheet;
  /** Whether the entry's roll behaviours react to the character's own rolls, and to other characters' rolls. */
  audiences: { own: boolean; others: boolean };
}

/** Which rolls the roll behaviours of `own` react to: `self` and `any` the character's own, `ally`, `otherPlayer` and `any` others'. */
function rollAudiences(own: readonly OwnSource[]): Sandbox['audiences'] {
  const audiences = { own: false, others: false };
  for (const item of own) for (const rule of item.source.automation.rules) {
    if (rule.trigger.type !== 'roll') continue;
    const audience = rule.trigger.audience ?? 'self';
    if (audience === 'self' || audience === 'any') audiences.own = true;
    if (audience !== 'self') audiences.others = true;
  }
  return audiences;
}

/**
 * Who makes the test roll: the ally when the entry only reacts to other characters' rolls, the GM's choice ("Who rolls") when it
 * reacts to both, else the character itself.
 */
export function rollerOf(box: Pick<Sandbox, 'audiences' | 'settings'>): Roller {
  const { own, others } = box.audiences;
  if (others && !own) return 'ally';
  return others && box.settings.roller === 'ally' ? 'ally' : 'self';
}

export const clone = <T>(value: T): T => structuredClone(value);

/** The entry with every automation left out (the "before" character of the passive numbers). */
function withoutAutomation(entry: CompendiumEntry): CompendiumEntry {
  const copy = clone(entry) as unknown as Record<string, unknown>;
  const strip = (value: unknown): void => {
    if (!isObject(value)) return;
    delete value.automation;
    for (const key of ['features', 'spells']) if (Array.isArray(value[key])) (value[key] as unknown[]).forEach(strip);
  };
  strip(copy);
  return copy as unknown as CompendiumEntry;
}

/** The catalogs with the entry under test in place of the catalog's own copy (or added, for a new entry). */
function substitute(data: RulesData, category: string, entry: CompendiumEntry): RulesData {
  const field: keyof RulesData | undefined = category === 'domain-cards' ? 'cards' : (['classes', 'ancestries', 'communities',
    'weapons', 'armor', 'consumables', 'items', 'transformations'] as const).find(item => item === category);
  if (!field) return data;
  const list = data[field].filter(item => item.id !== entry.id);
  return { ...data, [field]: [...list, entry] };
}

const link = (category: string, id: string) => ({ category, id, values: {} });

function byName<T extends { name: string }>(list: readonly T[], name: string, fallback: (item: T) => boolean): T | undefined {
  return list.find(item => item.name === name) ?? list.find(fallback);
}

/** The class the sample is built with: the entry's own class, a class with the card's domain, the GM's choice or the sample's. */
function chosenClass(data: RulesData, category: string, entry: CompendiumEntry, settings: TestSettings, sample: SampleCharacter): string {
  if (category === 'classes') return entry.kind === 'subclass' ? entry.parent ?? sample.className : entry.name;
  if (settings.className && findClass(data, settings.className)) return settings.className;
  if (category === 'domain-cards' && entry.domain) {
    const own = findClass(data, sample.className);
    if (own?.domains?.includes(entry.domain)) return sample.className;
    const fitting = classEntries(data).find(item => item.domains?.includes(entry.domain!));
    if (fitting) return fitting.name;
  }
  return findClass(data, sample.className) ? sample.className : classEntries(data)[0]?.name ?? sample.className;
}

/** Builds one sample sheet with `entry` placed on it. Throws with a plain message when the catalogs cannot build it. */
function buildSheet(catalogs: TestCatalogs, category: string, entry: CompendiumEntry, settings: TestSettings): { sheet: CharacterSheet; placement: string } {
  const sample = sampleOf(settings.sample);
  const data = substitute(catalogs.data, category, entry);
  const className = chosenClass(data, category, entry, settings, sample);
  const subclasses = subclassesOf(data, className);
  const subclass = category === 'classes' && entry.kind === 'subclass' ? entry.name
    : subclasses.includes(sample.subclass) ? sample.subclass : subclasses[0] ?? '';
  const level = Math.min(10, Math.max(1, Math.round(settings.level) || 1));
  const stage = category === 'classes' && entry.kind === 'subclass' && entry.stage ? entry.stage as 'foundation' : stageForLevel(level);
  const ancestry = category === 'ancestries' ? entry.name : byName(data.ancestries, sample.ancestry, () => true)?.name ?? '';
  const community = category === 'communities' ? entry.name : byName(data.communities, sample.community, () => true)?.name ?? '';
  const c: CharacterSheet = Object.assign(emptyCharacter(sample.name), { testingCharacter: true });
  try {
    applyTestingBuild(data, c, { className, subclass, stage, level, ancestry, community, multiclasses: [],
      ...category === 'transformations' && { transformation: entry.name,
        // A transformation that replaces the ancestry keeps one of its features: the first.
        ancestryFeature: ancestryFeatureChoices(data.ancestries, ancestry)[0]?.name } });
  } catch (error) {
    throw new Error(words(TEST_WORDS.buildFailed, { message: (error as Error).message }));
  }
  // A player's sheet, not a GM testing character: only the entry under test is in the loadout.
  delete c.testingCharacter;
  delete c.testingBuild;
  c.loadout = [];
  c.vault = [];
  const tier = tierOf(level);
  const weapon = byName(data.weapons, settings.weapon || sample.weapon,
    item => item.weapon?.slot === 'primary' && (item.tier ?? 1) <= tier);
  if (weapon?.weapon) c.activeWeapons = [{ ...weaponFrom(weapon), catalog: link('weapons', weapon.id) }];
  const armor = byName(data.armor, sample.armor, item => (item.tier ?? 1) <= tier && !!item.armor);
  if (armor?.armor) c.activeArmor = { ...armorFrom(armor), catalog: link('armor', armor.id) };
  let placement: string;
  switch (category) {
    case 'domain-cards':
      if (entry.domain && !c.domains.includes(entry.domain)) c.domains.push(entry.domain);
      c.loadout.push({ ...cardFrom(entry, c), catalog: link(category, entry.id) });
      placement = TEST_WORDS.placedCard;
      break;
    case 'weapons': {
      if (!entry.weapon) { placement = TEST_WORDS.placedNothing; break; }
      const made = weaponFrom(entry);
      const placed: Weapon = { ...made, catalog: made.catalog ?? link(category, entry.id) };
      const primary = c.activeWeapons.find(item => item.slot === 'Primary' && item.hands === 1);
      c.activeWeapons = placed.slot === 'Secondary' ? [...primary ? [primary] : [], placed] : [placed];
      placement = TEST_WORDS.placedWeapon;
      break;
    }
    case 'armor':
      if (entry.armor) c.activeArmor = { ...armorFrom(entry), catalog: link(category, entry.id) };
      placement = entry.armor ? TEST_WORDS.placedArmor : TEST_WORDS.placedNothing;
      break;
    case 'items': case 'consumables': {
      addToSheet(c, category, entry);
      const item = c.inventory.find(row => row.name === entry.name && !row.custom);
      if (item) {
        item.catalog = link(category, entry.id);
        if (category === 'consumables') item.qty = SAMPLE_SETUP.consumableQuantity;
      }
      placement = category === 'consumables' ? words(TEST_WORDS.placedConsumable, { count: SAMPLE_SETUP.consumableQuantity }) : TEST_WORDS.placedItem;
      break;
    }
    case 'classes': placement = entry.kind === 'subclass' ? TEST_WORDS.placedSubclass : TEST_WORDS.placedClass; break;
    case 'ancestries': placement = TEST_WORDS.placedAncestry; break;
    case 'communities': placement = TEST_WORDS.placedCommunity; break;
    case 'transformations': placement = TEST_WORDS.placedTransformation; break;
    default: placement = TEST_WORDS.placedNothing;
  }
  c.level = level;
  c.hope.on = Math.max(0, Math.min(c.hope.slots, Math.round(settings.hope)));
  c.stress.on = Math.max(0, Math.min(c.stress.slots, Math.round(settings.stress)));
  c.hp.on = Math.max(0, Math.min(c.hp.slots, Math.round(settings.hp)));
  syncAutomationState(c);
  syncDerived(c);
  c.armorTrack.on = Math.max(0, Math.min(c.armorTrack.slots, Math.round(settings.armorMarked)));
  return { sheet: c, placement };
}

/** The automation holders of an entry with their pointers: the entry itself, its features, its spells. */
function holders(entry: CompendiumEntry): Array<{ name: string; pointer: string; automation: unknown }> {
  const raw = entry as unknown as Record<string, unknown>;
  const found: Array<{ name: string; pointer: string; automation: unknown }> = [];
  if (raw.automation !== undefined) found.push({ name: entry.name, pointer: '/automation', automation: raw.automation });
  for (const key of ['features', 'spells']) {
    const list = raw[key];
    if (Array.isArray(list)) list.forEach((item, i) => {
      if (isObject(item) && item.automation !== undefined)
        found.push({ name: typeof item.name === 'string' ? item.name : '', pointer: `/${key}/${i}/automation`, automation: item.automation });
    });
  }
  return found;
}

/**
 * Builds the sandbox for the working copy `working` of an entry of `category`: the sample with the entry placed, its runtime
 * sources and the entry's own ones. Throws with a plain message when the sample cannot be built.
 */
export function buildSandbox(catalogs: TestCatalogs, category: string, working: Record<string, unknown>, settings: TestSettings): Sandbox {
  const loaded = loadCompendiumFile({ format: 'dmmap-daggerheart', version: 2, category, entries: [clone(working)] }, category);
  const entry = loaded.file.entries[0];
  if (!entry) throw new Error(TEST_WORDS.notLoaded);
  const { sheet, placement } = buildSheet(catalogs, category, entry, settings);
  const { sheet: without } = buildSheet(catalogs, category, withoutAutomation(entry), settings);
  const { sources, problems } = sheetSources(sheet);
  const instances = sheetInstances(sheet);
  const own: OwnSource[] = [];
  const ownProblems: Sandbox['problems'] = [];
  const missing: string[] = [];
  for (const holder of holders(entry)) {
    const text = JSON.stringify(holder.automation);
    const keys = instances.filter(instance => instance.name === holder.name && JSON.stringify(instance.automation) === text).map(instance => instance.key);
    if (!keys.length) { missing.push(holder.name); continue; }
    for (const key of keys) {
      const source = sources.find(item => item.key === key);
      if (source) { if (!own.some(item => item.source.key === key)) own.push({ source, pointer: holder.pointer, name: holder.name }); continue; }
      const problem = problems.find(item => item.source === key);
      if (problem) ownProblems.push({ text: words(TEST_WORDS.sourceProblem, { name: holder.name }), technical: problem.message });
    }
  }
  // The ally is a plain sample (no category: the entry is not placed on it).
  const { sheet: ally } = buildSheet(catalogs, '', entry, defaultSettings(allyOf(settings.sample)));
  return { catalogs, category, entry, settings, character: sheet, without, placement, sources, own, problems: ownProblems, missing,
    ally, audiences: rollAudiences(own) };
}

// ------------------------------------------------------------------------------------------------------------ dice

/** The sandbox's dice: the GM's fixed faces in order, then random ones. Every die is remembered for the trace. */
export class TestDice {
  private readonly fixed: number[];
  readonly rolled: Array<{ sides: number; face: number; fixed: boolean }> = [];
  constructor(text: string) {
    this.fixed = (text.match(/\d+/g) ?? []).map(Number).filter(n => Number.isInteger(n) && n > 0);
  }
  roll(sides: number): number {
    const next = this.fixed.shift();
    const face = next === undefined ? cryptoDie(sides) : Math.min(sides, Math.max(1, next));
    this.rolled.push({ sides, face, fixed: next !== undefined });
    return face;
  }
}

// ------------------------------------------------------------------------------------------------------------ context

/**
 * The runtime context of the sample, as the sheet builds it (sheet/automation-context.ts), starting from what earlier test runs
 * left.
 */
export function sandboxContext(box: Sandbox, interactions?: Interactions, dice?: TestDice): RuntimeContext {
  const c = box.character;
  // The sample's party: its ally, connected, so "pick an ally" steps have someone to pick (the real sheet's linked party members).
  const ally = { [SAMPLE_IDS.ally]: sheetActor(box.ally, SAMPLE_IDS.ally) };
  const party = [{ id: SAMPLE_IDS.ally, name: box.ally.name, connected: true }];
  const base = sheetContext(c, { sources: box.sources, fear: { value: box.settings.fear, max: 12 }, interactions, actors: ally, party,
    ...dice && { rollDice: dieByDie(sides => dice.roll(sides)) }, createId: randomId, ancestries: box.catalogs.data.ancestries });
  return { ...base, ...box.state && { state: clone(box.state) },
    optionTag: (source, optionId) => rollOptionTag(c, source, optionId),
    // Forms come from the loaded class catalog (the sheet asks the host for it).
    catalogForms: group => catalogFormSteps(box.catalogs.files.classes, group),
    rollAvailability: request => {
      if (request.trait === 'spellcast' && !canCastDomain(c)) return domainCastBlocker(c) ?? undefined;
      try { requestedRollTrait(c, request.trait); return undefined; } catch (error) { return (error as Error).message; }
    },
    deathMoveAvailability: () => deathActionBlocker(c) };
}

export const labelsOf = (box: Sandbox) => (source: RuntimeSource) => sourceLabels(box.character, source);
