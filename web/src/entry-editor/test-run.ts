// Task CE5: the "Test it" sandbox (docs/CATALOG_EDITOR.md, "Test it"). The working copy of the entry, unsaved edits included, is
// loaded the way the app loads a served catalog (`loadCompendiumFile`), put on a sample character built from the real catalogs
// (`applyTestingBuild`, then placed where the entry belongs: a card in the loadout, a weapon or armor equipped, an item in the
// inventory, or the class, subclass, ancestry, community or transformation the character is built with) and run through the real
// runtime and sheet surfaces: `sheetSources`/`sheetContext` (dispatch.ts), `sourceView`, `rollOptionViews`, `rollTriggerViews`,
// `ruleBlocker`, `runRule`, `commitRuns`/`actionReport`, `rollModifierParts`, `foldBeforeRoll` (surfaces.ts), `postedRoll` and
// `chatReport` (v2-sheet.ts). Nothing goes to the host: what a run would commit stays in this sandbox (the next run starts from it
// until the test is reset), its chat report and rolls become chat entries for `renderLogEntry`, and the dice are the GM's fixed faces
// ("roll as") or local random ones. What only the host does during play (applying a change to a roll in chat, event rules, claims)
// is said in a note instead of being imitated.
//
// Every run also gives a trace in plain words (TEST_WORDS): the condition, the questions asked and answered, the dice, each change
// with before and after numbers, and why a run stopped. Ids and JSON appear only in each line's `technical` part (expert view).

import { loadCompendiumFile } from '../daggerheart/catalog-loader';
import { armorFrom, addToSheet, cardFrom, weaponFrom, type CompendiumEntry, type CompendiumFile } from '../daggerheart/compendium';
import { emptyCharacter, type CharacterSheet, type TraitName, type Weapon } from '../daggerheart/data';
import { sourceInstances as sheetInstances, syncAutomationState } from '../daggerheart/automation-state';
import { sharedText } from '../daggerheart/text-catalog';
import { sheetRollEvent } from '../daggerheart/sheet-roll-event';
import { activeWeapons, damageContributions, derivedStats, rollBonus, syncDerived, traitContributions, traitTotal } from '../daggerheart/engine';
import { applyTestingBuild } from '../daggerheart/testing';
import { ancestryFeatureChoices, classEntries, findClass, subclassesOf, type RulesData } from '../daggerheart/rules';
import { canCastDomain, catalogFormSteps, domainCastBlocker } from '../daggerheart/druid';
import { deathActionBlocker } from '../daggerheart/death';
import { formatActionReport } from '../daggerheart/action-summary';
import { trackNoun } from '../daggerheart/texts';
import { TRAIT_ORDER } from '../daggerheart/data';
import {
  chatReport, deathMoveStep, helpStep, postedRoll, requestedRollTrait, silentRun, sourceLabels, v2OptionTag, v2RollSource,
  type PostedRoll,
} from '../daggerheart/v2-sheet';
import { sheetActor, sheetContext, sheetSources } from '../automation-v2/dispatch';
import { isObject } from '../automation-v2/diagnostics';
import type { JsonValue, RollContextData } from '../automation-v2/evaluate';
import { dialogInteractions } from '../automation-v2/interactions';
import {
  CANCELLED, counterUses, cryptoDie, poolDefinitionByKey, rollMatches, ruleCondition, runRule, sourcePoolLabel, type Interactions, type Operation,
  type RollMeta, type RuntimeContext, type RuntimeDiagnostic, type RuntimeSource, type WorkflowState,
} from '../automation-v2/runtime';
import {
  commitRuns, declarations, emptyBeforeRollFold, foldBeforeRoll, isPostedRollChange, passiveDamagePools, rollModifierParts,
  rollOptionViews, rollTriggerViews, ruleBlocker, ruleRollTitle, sourceView, stepAt, type Completed, type RollRuleView,
  type SourceView,
} from '../automation-v2/surfaces';
import { ruleText } from '../automation-v2/required-texts';
import { formatText } from '../daggerheart/texts';
import type { Rule } from '../automation-v2/schema';
import { isRollRewardRule } from '../automation-v2/validate';
import { buildCondition, parseCondition } from './expressions';
import type { LogEntry } from '../chat';
import type { ChatMessage, RollContribution, RollDetail, RollMessage, RollSource } from '../protocol';
import { randomId } from '../random-id';
import type { EditorHttp } from './host-api';
import { describeTrigger, summarizeRule, summarizeSteps, summaryNames } from './summary';
import { STEPS } from './descriptors';
import { SITUATIONS, TEST_WORDS, words, type SituationId } from './editor-words';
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
    files[category] = loadCompendiumFile(result.body, category, { convert: false }).file;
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

const clone = <T>(value: T): T => structuredClone(value);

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
  const tier = level <= 1 ? 1 : level <= 4 ? 2 : level <= 7 ? 3 : 4;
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
  const loaded = loadCompendiumFile({ format: 'dmmap-daggerheart', version: 2, category, entries: [clone(working)] }, category, { convert: false });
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

const TERM = /([+-]?)\s*(?:(\d*)d(\d+)(?:k([hl])(\d+))?|(\d+))/gi;

/** Rolls a contribution's expression ("2d6+1", "-1d4", "3") with the sandbox dice. */
function rollExpression(expression: string, dice: TestDice): { rolls: number[]; total: number } {
  const rolls: number[] = [];
  let total = 0;
  for (const term of expression.matchAll(TERM)) {
    const sign = term[1] === '-' ? -1 : 1;
    if (term[6] !== undefined) { total += sign * Number(term[6]); continue; }
    const faces = Array.from({ length: Math.min(100, Number(term[2] || 1)) }, () => dice.roll(Number(term[3])));
    rolls.push(...faces);
    const keep = term[5] === undefined ? faces.length : Number(term[5]);
    const kept = [...faces].sort((a, b) => term[4] === 'l' ? a - b : b - a).slice(0, keep);
    total += sign * kept.reduce((sum, face) => sum + face, 0);
  }
  return { rolls, total };
}

// ------------------------------------------------------------------------------------------------------------ trace

/** One line of the step-by-step list. `technical` (ids, JSON, the runtime's own message) shows only in expert view. */
export interface TraceEntry {
  text: string;
  tone: 'ok' | 'stop' | 'info' | 'ask';
  technical?: string;
  /** The step (or behaviour) the line is about, to open it in the Automation tab: pointers inside the entry. */
  place?: { source: string; rule?: string; step?: string };
}

export interface RunResult {
  status: 'completed' | 'skipped' | 'cancelled' | 'failed' | 'blocked';
  trace: TraceEntry[];
  chat: LogEntry[];
  /** The roll this run posted, whose after-roll behaviours can be tried next. */
  posted?: PostedRoll;
  /**
   * The roll in chat as an after-roll run changed it (its new Hope or Fear, which the host sets in play): the chat preview shows
   * this card in place of the one with the same id, and `posted` is the changed roll.
   */
  rollUpdate?: RollMessage;
}

/** How a resource of a change or spend is called in words; never an id (an unnamed one is "a resource of this entry"). */
function resourceWords(ctx: RuntimeContext, json: JsonValue | undefined, amount: number): string {
  const target = isObject(json) && isObject(json.resource) ? json.resource as Record<string, unknown> : undefined;
  if (!target) return TEST_WORDS.someResource;
  if (typeof target.track === 'string') return trackNoun(target.track, amount);
  const sources = Object.values(ctx.sources ?? {});
  if (typeof target.pool === 'string') {
    const definition = poolDefinitionByKey(sources, target.pool);
    const label = definition ? declarations(definition.source.automation).resources.find(item => item.id === definition.resource)?.label
      : target.pool.startsWith('source:') ? sourcePoolLabel(sources, target.pool) : undefined;
    return label && label !== target.pool ? label : TEST_WORDS.sharedPool;
  }
  const owner = typeof target.source === 'string' ? ctx.sources?.[target.source] : undefined;
  return owner && declarations(owner.automation).resources.find(item => item.id === target.resource)?.label || TEST_WORDS.someResource;
}

const num = (value: JsonValue | undefined): number | undefined => typeof value === 'number' && Number.isFinite(value) ? value : undefined;
const signed = (n: number) => n >= 0 ? `+${n}` : String(n);

function diceWords(value: JsonValue | undefined): string {
  if (!isObject(value)) return '';
  const count = num(value.count as JsonValue), sides = num(value.sides as JsonValue), bonus = num(value.bonus as JsonValue);
  if (count === undefined || sides === undefined) return '';
  return `${value.subtract === true ? '-' : '+'}${count}d${sides}${bonus ? signed(bonus) : ''}`;
}

function rollTotal(value: JsonValue | undefined): number | undefined {
  if (!isObject(value)) return undefined;
  const inner = isObject(value.roll) ? value.roll : value;
  return num(inner.total as JsonValue);
}

/** One runtime operation in plain words. */
export function operationWords(ctx: RuntimeContext, op: Operation): string {
  const amount = num(op.amount) ?? 0;
  const between = (before: JsonValue | undefined, after: JsonValue | undefined) =>
    num(before) !== undefined && num(after) !== undefined ? words(TEST_WORDS.op.between, { before: num(before)!, after: num(after)! }) : '';
  switch (op.type) {
    case 'spend': return words(TEST_WORDS.op.spend, { amount, resource: resourceWords(ctx, op.resource, amount), between: between(op.before, op.after) });
    case 'change': {
      const resource = resourceWords(ctx, op.resource, amount);
      const key = op.operation === 'set' ? 'set' : op.operation === 'gain' ? 'gain' : op.operation === 'mark' ? 'mark' : 'clear';
      return words(TEST_WORDS.op[key], { amount: op.operation === 'set' ? num(op.after) ?? 0 : amount, resource, between: between(op.before, op.after) });
    }
    case 'changeFear': return words(TEST_WORDS.op.fear, { between: between(op.before, op.after) });
    case 'use': return words(TEST_WORDS.op.use, { used: num(op.used) ?? 0, max: num(op.max) ?? 0 });
    case 'consumeItem': return words(TEST_WORDS.op.consume, { amount, between: between(op.before, op.after) });
    case 'applyEffect': {
      const effect = isObject(op.effect) ? op.effect : {};
      return words(TEST_WORDS.op.applyEffect, { effect: typeof effect.name === 'string' ? effect.name : TEST_WORDS.anEffect });
    }
    case 'removeEffect': return TEST_WORDS.op.removeEffect;
    case 'setState': return op.clear === true ? TEST_WORDS.op.clearState : TEST_WORDS.op.setState;
    case 'rollModifier': {
      const value = num(op.value);
      const text = `${value ? signed(value) : ''}${diceWords(op.dice as JsonValue)}`;
      return text ? words(TEST_WORDS.op.rollModifier, { amount: text }) : TEST_WORDS.op.rollModifierNone;
    }
    case 'rollDifficulty': return words(TEST_WORDS.op.difficulty, { value: num(op.value) ?? 0 });
    case 'rollTrait': return words(TEST_WORDS.op.trait, { trait: String(op.trait) });
    case 'rollOutcome': return op.outcome === 'fear' ? TEST_WORDS.op.withFear : TEST_WORDS.op.withHope;
    case 'report': return typeof op.text === 'string' ? words(TEST_WORDS.op.report, { text: op.text }) : TEST_WORDS.op.reportEmpty;
    case 'roll': case 'chatRoll': case 'damageRoll': case 'table': case 'editDice':
      return words(TEST_WORDS.op.rolled, { total: rollTotal(op.roll) ?? 0 });
    case 'requestRoll': return TEST_WORDS.op.requestRoll;
    case 'requestChatRoll': case 'hostRoll': return TEST_WORDS.op.chatRoll;
    case 'requestDamage': return TEST_WORDS.op.damage;
    case 'modify': return words(TEST_WORDS.op.modify, { amount: signed(num(op.value) ?? 0) });
    default: {
      const name = Object.hasOwn(STEPS, op.type) ? STEPS[op.type].name : TEST_WORDS.op.other;
      return words(TEST_WORDS.op.generic, { name });
    }
  }
}

/** The plain-words reason of a failed run, and the step it stopped at. */
function failure(own: OwnSource, rule: Rule, diagnostic: RuntimeDiagnostic | undefined): TraceEntry {
  const path = diagnostic?.path ?? '';
  const step = stepAt(own.source.automation, path);
  const ruleIndex = own.source.automation.rules.indexOf(rule);
  const top = /^\/rules\/\d+\/steps\/(\d+)/.exec(path);
  const summary = step ? summarizeSteps([step], { names: summaryNames(own.source.automation) })[0]?.text.replace(/.$/, '') : undefined;
  const code = diagnostic?.code ?? '';
  const reason = code === 'unavailable' || code === 'inventory' ? diagnostic!.message
    : Object.hasOwn(TEST_WORDS.fail, code) ? TEST_WORDS.fail[code as keyof typeof TEST_WORDS.fail] : TEST_WORDS.fail.other;
  const text = step && top ? words(TEST_WORDS.stoppedAtStep, { n: Number(top[1]) + 1, step: summary ?? '', reason })
    : words(TEST_WORDS.stopped, { reason });
  const rulePointer = ruleIndex >= 0 ? `${own.pointer}/rules/${ruleIndex}` : undefined;
  return { text, tone: 'stop', ...diagnostic && { technical: `${diagnostic.code} at ${path || '/'}: ${diagnostic.message}` },
    ...rulePointer && { place: { source: own.pointer, rule: rulePointer, ...top && { step: `${own.pointer}${top[0]}` } } } };
}

function operationTrace(ctx: RuntimeContext, operations: readonly Operation[], trace: TraceEntry[]): void {
  for (const op of operations) trace.push({ text: operationWords(ctx, op), tone: 'ok', technical: JSON.stringify(op) });
}

function diceTrace(dice: TestDice, from: number, trace: TraceEntry[]): void {
  for (const die of dice.rolled.slice(from))
    trace.push({ text: words(die.fixed ? TEST_WORDS.dieFixed : TEST_WORDS.dieRandom, { sides: die.sides, face: die.face }), tone: 'info' });
}

// ------------------------------------------------------------------------------------------------------------ context

/** The runtime context of the sample, as the sheet builds it (v2-sheet.ts), starting from what earlier test runs left. */
export function sandboxContext(box: Sandbox, interactions?: Interactions, dice?: TestDice): RuntimeContext {
  const c = box.character;
  // The sample's party: its ally, connected, so "pick an ally" steps have someone to pick (the real sheet's linked party members).
  const ally = { [SAMPLE_IDS.ally]: sheetActor(box.ally, SAMPLE_IDS.ally) };
  const party = [{ id: SAMPLE_IDS.ally, name: box.ally.name, connected: true }];
  const base = sheetContext(c, { sources: box.sources, fear: { value: box.settings.fear, max: 12 }, interactions, actors: ally, party,
    ...dice && { rollDie: (sides: number) => dice.roll(sides) }, createId: randomId, ancestries: box.catalogs.data.ancestries });
  return { ...base, ...box.state && { state: clone(box.state) },
    optionTag: (source, optionId) => v2OptionTag(c, source, optionId),
    // Forms come from the loaded class catalog (the sheet asks the host for it).
    catalogForms: group => catalogFormSteps(box.catalogs.files.classes, group),
    rollAvailability: request => {
      if (request.trait === 'spellcast' && !canCastDomain(c)) return domainCastBlocker(c) ?? undefined;
      try { requestedRollTrait(c, request.trait); return undefined; } catch (error) { return (error as Error).message; }
    },
    deathMoveAvailability: () => deathActionBlocker(c) };
}

const labelsOf = (box: Sandbox) => (source: RuntimeSource) => sourceLabels(box.character, source);

// ------------------------------------------------------------------------------------------------------------ player view

export interface PassiveChange { label: string; before: number; after: number }
export interface BehaviourNote { text: string; place: { source: string; rule: string } }

export interface PlayerView {
  rows: Array<{ own: OwnSource; label: string; view?: SourceView; problem?: { text: string; technical: string } }>;
  /** Sheet numbers the entry's passive behaviours change (only the changed ones). */
  passive: PassiveChange[];
  /** Behaviours the sheet does not show as a button or roll option, said in words (when they run, and that the host does it). */
  notes: BehaviourNote[];
}

function sheetNumbers(c: CharacterSheet): Array<[string, number]> {
  const stats = derivedStats(c);
  return [
    [TEST_WORDS.stats.evasion, stats.evasion], [TEST_WORDS.stats.armorSlots, stats.armorSlots], [TEST_WORDS.stats.major, stats.major],
    [TEST_WORDS.stats.severe, stats.severe], [TEST_WORDS.stats.proficiency, stats.proficiency], [TEST_WORDS.stats.loadoutMax, stats.loadoutMax],
    [TEST_WORDS.stats.hp, c.hp.slots], [TEST_WORDS.stats.stress, c.stress.slots], [TEST_WORDS.stats.hope, c.hope.slots],
    ...TRAIT_ORDER.map(trait => [trait as string, traitTotal(c, trait)] as [string, number]),
  ];
}

/** Why a behaviour of the entry is not a button or option here, or undefined when it is one. */
function noteFor(rule: Rule): keyof typeof TEST_WORDS.notes | undefined {
  const trigger = rule.trigger;
  switch (trigger.type) {
    case 'action':
      if (trigger.visibility === 'chat') return 'chatAction';
      if ((trigger.timing ?? 'action') !== 'action') return 'restAction';
      return rule.presentation?.hidden ? 'hiddenAction' : undefined;
    case 'passive': return undefined;
    // A roll dialog lists only the roller's own sheet: an option for another character's roll is never offered.
    case 'roll': return trigger.phase === 'before' && (trigger.audience === 'ally' || trigger.audience === 'otherPlayer') ? 'beforeOthers' : undefined;
    case 'event': return 'event';
    case 'watch': return 'watch';
    case 'claim': return 'claim';
    default: return 'other';
  }
}

/** What the sheet shows for the entry: its rows (buttons, resources, uses), the numbers it changes, and notes. */
export async function playerView(box: Sandbox): Promise<PlayerView> {
  const ctx = sandboxContext(box);
  const rows: PlayerView['rows'] = [];
  for (const own of box.own) {
    const label = own.source.label ?? own.source.name;
    try {
      rows.push({ own, label, view: await sourceView(ctx, own.source, sourceLabels(box.character, own.source)) });
    } catch (error) {
      rows.push({ own, label, problem: { text: words(TEST_WORDS.viewProblem, { name: own.name }), technical: (error as Error).message } });
    }
  }
  const before = new Map(sheetNumbers(box.without));
  const passive = sheetNumbers(box.character).filter(([label, after]) => before.get(label) !== after)
    .map(([label, after]) => ({ label, before: before.get(label) ?? 0, after }));
  const notes: BehaviourNote[] = [];
  for (const own of box.own) own.source.automation.rules.forEach((rule, i) => {
    const kind = noteFor(rule);
    if (!kind) return;
    const when = describeTrigger(rule.trigger, { names: summaryNames(own.source.automation) });
    notes.push({ text: words(TEST_WORDS.notes[kind], { name: ruleText(rule, 'label'), when }),
      place: { source: own.pointer, rule: `${own.pointer}/rules/${i}` } });
  });
  return { rows, passive, notes };
}

// ------------------------------------------------------------------------------------------------------------ interactions

/** Collects what a run asks, rolls and posts. */
interface RunEnv {
  box: Sandbox;
  dice: TestDice;
  trace: TraceEntry[];
  chat: LogEntry[];
  /** The title of the run's rolls (its `texts.roll`), the run's source and rule. */
  rollTitle?: string;
  rollSource?: RollSource;
  posted?: PostedRoll;
  /** The roll in chat as the run's after-roll changes left it (`RunResult.rollUpdate`). */
  rollUpdate?: RollMessage;
}

const firstIds = <T>(items: readonly T[], min: number, max: number, id: (item: T) => string) =>
  items.slice(0, Math.max(1, Math.min(max, Math.max(min, 1)))).map(id);

/** The sample's chat message stub (who posts it and when). */
function sender(box: Sandbox) {
  return { id: randomId(), ts: Date.now(), fromId: SAMPLE_IDS.player, from: box.character.name };
}

/** The ally's: another player's character (`actorId` makes the sample's sheet read it as another character's roll). */
function allySender(box: Sandbox) {
  return { fromId: SAMPLE_IDS.ally, from: box.ally.name, actorId: SAMPLE_IDS.ally };
}

/**
 * A roll in chat as the sample's sheet sees it (`postedRoll`): its own roll, or the ally's roll with the identity the host stores
 * on it, seen by the sample's player (another player than the ally's, so `otherPlayer` behaviours match too).
 */
function seenRoll(box: Sandbox, message: RollMessage): PostedRoll | undefined {
  return postedRoll(box.character, message, undefined, SAMPLE_IDS.player, SAMPLE_IDS.player);
}

/** The host's `rollIdentity` of a roll the ally made with `weapon` (RollIdentity.java): its own weapon. */
function allyIdentity(weapon: Weapon | undefined): RollMessage['rollIdentity'] {
  return weapon ? { weapon: { name: weapon.name, range: weapon.range, damageType: weapon.damageType, own: true,
    slot: weapon.slot === 'Secondary' ? 'secondary' : 'primary' } } : undefined;
}

/** A roll card of contributions, rolled with the sandbox dice, as the roll owner would post it (the host rolls it in play). */
function rollCard(env: RunEnv, contributions: readonly RollContribution[], extra: Partial<RollMessage>): RollMessage {
  const breakdown: RollDetail[] = contributions.map(part => ({ ...part, ...rollExpression(part.expression, env.dice) }));
  const expression = contributions.map(part => part.expression).join('+').replace(/\+-/g, '-').replace(/\+\+/g, '+');
  return { ...sender(env.box), expression, rolls: breakdown.flatMap(detail => detail.rolls),
    total: breakdown.reduce((sum, detail) => sum + detail.total, 0), breakdown, ...extra };
}

function dualityParts(c: CharacterSheet, trait: TraitName | undefined, hopeSides = 12, fearSides = 12): RollContribution[] {
  return [
    { label: sharedText('roll.breakdown.hopeDie'), expression: `1d${hopeSides}` },
    { label: sharedText('roll.breakdown.fearDie'), expression: `1d${fearSides}` },
    ...trait ? traitContributions(c, trait) : [],
  ];
}

/** Fills the chat and the posted roll of a requested Duality roll (`requestRoll`), and returns its roll data. */
function requestedRoll(env: RunEnv, request: import('../automation-v2/runtime').RollRequest) {
  const c = env.box.character;
  let trait: TraitName | undefined;
  try { trait = requestedRollTrait(c, request.trait); } catch { trait = undefined; }
  const tags = [request.reaction ? 'reaction' : 'action', ...trait ? [`trait:${trait}`] : [], ...request.attack ? ['attack'] : [],
    ...request.trait === 'spellcast' ? ['spellcast'] : []];
  const weapon = request.attack ? activeWeapons(c)[0] : undefined;
  const difficulty = request.difficulty ?? difficultyOf(env.box.settings);
  const message = rollCard(env, [...dualityParts(c, trait), ...rollBonus(c, tags, weapon, true, { tags }).contributions], {
    kind: 'duality', source: tags.join(','), ...env.rollTitle && { label: env.rollTitle }, ...difficulty !== undefined && { difficulty },
    ...weapon && { weapon: weapon.name }, ...env.rollSource && { rollSource: env.rollSource } });
  env.chat.push({ kind: 'roll', m: message });
  env.posted = postedRoll(c, message);
  env.trace.push({ text: TEST_WORDS.requestedRollDone, tone: 'info' });
  return env.posted?.roll ?? CANCELLED;
}

/** The interactions of a sandbox run: first answers (`auto`) or the player's own dialogs (`ask`); rolls use the sandbox dice. */
function sandboxInteractions(env: RunEnv, title: string, inline?: { amounts: Map<string, number>; choices: Map<string, string> }): Interactions {
  const asked = (prompt: string, answer: string) => env.trace.push({ text: words(TEST_WORDS.asked, { prompt, answer }), tone: 'ask' });
  const auto: Interactions = {
    choose: request => {
      const inlineAnswer = request.binding ? inline?.choices.get(request.binding) : undefined;
      const ids = inlineAnswer !== undefined ? [inlineAnswer] : firstIds(request.options, request.min, request.max, option => option.id);
      asked(request.prompt, request.options.filter(option => ids.includes(option.id)).map(option => option.label).join(', '));
      return ids;
    },
    selectTargets: request => {
      const ids = firstIds(request.candidates, request.min, request.max, item => item.id);
      asked(request.prompt, request.candidates.filter(item => ids.includes(item.id)).map(item => item.name).join(', '));
      return ids;
    },
    selectEntities: request => {
      const ids = firstIds(request.candidates, request.min, request.max, item => item.id);
      asked(request.prompt, request.candidates.filter(item => ids.includes(item.id)).map(item => item.name).join(', '));
      return ids;
    },
    selectDice: request => {
      const picked = request.dice.slice(0, Math.max(1, request.min));
      asked(request.prompt, picked.map(die => `d${die.sides}: ${die.face}`).join(', '));
      return picked.map(die => die.index);
    },
    requestAmount: request => {
      const inlineAnswer = request.binding ? inline?.amounts.get(request.binding) : request.as ? inline?.amounts.get(request.as) : undefined;
      const value = inlineAnswer ?? Math.min(request.max, Math.max(request.min, 1));
      asked(request.prompt, String(value));
      return value;
    },
    summonEntities: request => {
      const pool = request.pools[0];
      const count = pool ? Math.max(0, Math.min(request.perAction, pool.space, request.room ?? request.perAction)) : 0;
      asked(request.prompt, pool ? `${count} ${pool.name}` : '0');
      return pool && count ? { [pool.id]: count } : {};
    },
    transform: request => {
      const forms = request.forms as unknown as Array<{ name: string; tier?: number; evolved?: unknown; hybrid?: unknown }>;
      const form = forms.find(item => (item.tier ?? 1) <= request.tier && !item.evolved && !item.hybrid) ?? forms[0];
      if (!form) return CANCELLED;
      asked(request.prompt, form.name);
      return { form: form.name, ...request.evolution && { trait: 'Strength' as const } };
    },
  };
  const own: Interactions = {
    borrowCard: () => { env.trace.push({ text: TEST_WORDS.borrowHost, tone: 'stop' }); return CANCELLED; },
    requestRoll: request => requestedRoll(env, request),
    requestChatRoll: request => {
      const contributions: RollContribution[] = [...request.base ? [{ label: request.base.label, expression: String(request.base.value) }] : [],
        { label: request.label, expression: `${request.count}d${request.sides ?? 6}${request.keep !== undefined ? `kh${request.keep}` : ''}` },
        ...request.bonus ? [{ label: request.label, expression: String(request.bonus) }] : []];
      env.chat.push({ kind: 'roll', m: rollCard(env, contributions, { label: request.label, kind: request.damage ? 'damage' : 'dice',
        ...request.damage && { source: 'damage' }, ...env.rollSource && { rollSource: env.rollSource } }) });
      env.trace.push({ text: TEST_WORDS.chatRollHost, tone: 'info' });
      return true;
    },
    requestDamage: request => {
      const c = env.box.character;
      const weapon = request.weapon !== undefined ? activeWeapons(c)[0] : undefined;
      const tags = ['damage', ...request.damageType === 'magic' ? ['magicdamage'] : [], ...request.spell ? ['spelldamage'] : []];
      const parts: RollContribution[] = weapon ? damageContributions(c, weapon, rollBonus(c, tags, weapon, true, { tags }))
        : request.dice ? [{ label: env.rollTitle ?? title, expression: `${request.dice.count}d${request.dice.sides}${request.dice.bonus ? signed(request.dice.bonus) : ''}` }]
        : [];
      if (parts.length) env.chat.push({ kind: 'roll', m: rollCard(env, parts, { kind: 'damage', source: tags.join(','),
        ...env.rollTitle && { label: env.rollTitle }, ...weapon && { weapon: weapon.name }, ...env.rollSource && { rollSource: env.rollSource } }) });
      env.trace.push({ text: TEST_WORDS.damageDialog, tone: 'info' });
      return true;
    },
  };
  if (env.box.settings.answers === 'ask') {
    const dialogs = dialogInteractions({ title });
    return { ...dialogs, ...own, ...inline && { choose: auto.choose, requestAmount: auto.requestAmount } };
  }
  return { ...auto, ...own };
}

function difficultyOf(settings: TestSettings): number | undefined {
  const value = Number(settings.difficulty);
  return settings.difficulty.trim() && Number.isInteger(value) && value > 0 ? value : undefined;
}

// ------------------------------------------------------------------------------------------------------------ runs

/** The condition line of a run's trace: offered because…, or not offered. Undefined for a rule without a condition. */
function conditionTrace(ctx: RuntimeContext, own: OwnSource, rule: Rule, event?: Record<string, unknown>): TraceEntry | undefined {
  if (rule.condition === undefined) return undefined;
  const summary = summarizeRuleCondition(own, rule);
  const result = ruleCondition(ctx, own.source, rule, event);
  if (!result.ok) return { text: words(TEST_WORDS.conditionError, { condition: summary }), tone: 'stop', technical: result.diagnostic.message };
  return { text: words(result.value ? TEST_WORDS.conditionMet : TEST_WORDS.conditionNotMet, { condition: summary }), tone: result.value ? 'ok' : 'stop' };
}

function summarizeRuleCondition(own: OwnSource, rule: Rule): string {
  return summarizeRule(rule, { names: summaryNames(own.source.automation) }).condition ?? TEST_WORDS.someCondition;
}

/** The chat report of a completed run, as the sheet posts it (`chatReport`, `formatActionReport`). */
function reportEntry(box: Sandbox, own: OwnSource, rule: Rule, result: Completed, runs: ReturnType<typeof commitRuns>): LogEntry | undefined {
  const report = runs[0]?.report;
  if (!report || silentRun(rule, report)) return undefined;
  const rollSource = v2RollSource(box.character, own.source);
  const posted = chatReport(box.character, report, rollSource, { source: own.source, rule, maxClaims: result.inviteMaxClaims });
  const rolls = result.operations.filter(op => ['roll', 'chatRoll', 'damageRoll', 'table', 'editDice', 'requestRoll'].includes(op.type)
    && op.roll !== undefined) as unknown as Array<Record<string, unknown>>;
  const message: ChatMessage = { ...sender(box), text: formatActionReport({ title: posted.title, lines: posted.lines, character: box.character.name }),
    ...posted.rollSource && { rollSource: posted.rollSource }, ...rolls.length && { automationRolls: rolls } };
  return { kind: 'chat', m: message };
}

/**
 * The roll in chat with the new Hope or Fear of an after-roll run's `rollOutcome`, as the host sets it in play (the message's
 * `outcome`; dice and total stay). Undefined when the run does not change the outcome.
 */
function outcomeChanged(posted: PostedRoll, operations: readonly Operation[]): RollMessage | undefined {
  const last = operations.filter(op => op.type === 'rollOutcome').at(-1);
  const outcome = last?.outcome === 'hope' || last?.outcome === 'fear' ? last.outcome : undefined;
  return outcome && posted.message.kind === 'duality' ? { ...posted.message, outcome } : undefined;
}

/** Notes for what the host does with a completed run in play. */
function hostNotes(rule: Rule, operations: readonly Operation[], trace: TraceEntry[], phase?: 'after', shown?: RollMessage): void {
  if (phase === 'after' && operations.some(isPostedRollChange)) {
    const others = operations.some(op => isPostedRollChange(op) && op.type !== 'rollOutcome');
    if (shown && !others) trace.push({ text: words(TEST_WORDS.postedOutcomeShown,
      { outcome: shown.outcome === 'fear' ? TEST_WORDS.outcomeFear : TEST_WORDS.outcomeHope }), tone: 'info' });
    else trace.push({ text: shown ? TEST_WORDS.postedRollPartly : TEST_WORDS.postedRollHost, tone: 'info' });
  }
  if (rule.invite) trace.push({ text: TEST_WORDS.inviteHost, tone: 'info' });
  if (rule.followUp) trace.push({ text: TEST_WORDS.followUpHost, tone: 'info' });
}

/**
 * Presses a button of the entry: the rule runs on the sample as the sheet runs it (blocker, confirmation, `runRule`, the commit
 * runs and their report), with sandbox answers and dice. What it changed becomes the sandbox's state.
 */
export async function runAction(box: Sandbox, own: OwnSource, rule: Rule): Promise<RunResult> {
  const env: RunEnv = { box, dice: new TestDice(box.settings.dice), trace: [], chat: [] };
  const label = ruleText(rule, 'label');
  const labels = sourceLabels(box.character, own.source);
  env.rollTitle = ruleRollTitle(own.source, rule, labels);
  env.rollSource = v2RollSource(box.character, own.source);
  env.trace.push({ text: words(TEST_WORDS.pressed, { label }), tone: 'info' });
  if (helpStep(rule)) { env.trace.push({ text: TEST_WORDS.helpAllyHost, tone: 'stop' }); return { status: 'blocked', trace: env.trace, chat: [] }; }
  if (deathMoveStep(rule)) { env.trace.push({ text: TEST_WORDS.deathMoveHost, tone: 'stop' }); return { status: 'blocked', trace: env.trace, chat: [] }; }
  const ctx = sandboxContext(box, sandboxInteractions(env, label), env.dice);
  return finishRun(env, ctx, own, rule, undefined, undefined);
}

async function finishRun(env: RunEnv, ctx: RuntimeContext, own: OwnSource, rule: Rule,
  event: Record<string, unknown> | undefined, posted: PostedRoll | undefined): Promise<RunResult> {
  const box = env.box;
  const condition = conditionTrace(ctx, own, rule, event);
  if (condition) env.trace.push(condition);
  const blocker = await ruleBlocker(ctx, own.source, rule, event);
  if (blocker) {
    env.trace.push({ text: words(TEST_WORDS.blocked, { reason: blocker }), tone: 'stop' });
    return { status: 'blocked', trace: env.trace, chat: env.chat };
  }
  if (rule.presentation?.confirm) {
    const text = formatText(rule.presentation.confirm, { actor: box.character.name, source: own.source.name, label: rule.label });
    env.trace.push({ text: words(TEST_WORDS.confirmed, { text }), tone: 'ask' });
  }
  const start = env.dice.rolled.length;
  const result = await runRule(ctx, own.source, rule.id, event);
  diceTrace(env.dice, start, env.trace);
  switch (result.status) {
    case 'skipped':
      env.trace.push({ text: TEST_WORDS.skipped, tone: 'stop', technical: result.reason });
      return { status: 'skipped', trace: env.trace, chat: env.chat };
    case 'cancelled':
      env.trace.push({ text: TEST_WORDS.cancelled, tone: 'stop' });
      return { status: 'cancelled', trace: env.trace, chat: env.chat };
    case 'failed':
      env.trace.push(failure(own, rule, result.diagnostics[0]));
      return { status: 'failed', trace: env.trace, chat: env.chat };
  }
  operationTrace(ctx, result.operations, env.trace);
  const runs = commitRuns(ctx, box.sources, own.source, rule, result, sourceLabels(box.character, own.source),
    { ...event && { event }, ...posted && { phase: 'after' as const, roll: posted.ref } });
  const report = reportEntry(box, own, rule, result, runs);
  if (report) env.chat.push(report);
  else env.trace.push({ text: TEST_WORDS.noReport, tone: 'info' });
  const changed = posted && outcomeChanged(posted, result.operations);
  hostNotes(rule, result.operations, env.trace, posted ? 'after' : undefined, changed);
  box.state = clone(result.state);
  if (changed) {
    env.rollUpdate = changed;
    const repost = seenRoll(box, changed);
    if (repost) env.posted = repost;
  }
  env.trace.push({ text: TEST_WORDS.finished, tone: 'ok' });
  return { status: 'completed', trace: env.trace, chat: env.chat, ...env.posted && { posted: env.posted },
    ...env.rollUpdate && { rollUpdate: env.rollUpdate } };
}

// ------------------------------------------------------------------------------------------------------------ rolls

export interface RollSituation {
  roll: RollContextData;
  meta: RollMeta;
  tags: string[];
  weapon?: Weapon;
  trait?: TraitName;
  rollSource?: RollSource;
  /** The entry's roll options for this roll, as the roll dialog shows them. */
  views: RollRuleView[];
  /** What the entry's passive behaviours add to this roll by themselves. */
  passive: RollContribution[];
  /** Who makes the roll (`rollerOf`): on the ally's roll the entry offers no options and adds nothing by itself. */
  roller: Roller;
}

const DUALITY: ReadonlySet<SituationId> = new Set(['action', 'attack', 'spellcast', 'reaction']);

function highestTrait(c: CharacterSheet): TraitName {
  return TRAIT_ORDER.reduce((best, name) => traitTotal(c, name) > traitTotal(c, best) ? name : best);
}

/** The roll of a situation ("an attack roll with the equipped weapon"), and the entry's options for it. */
export async function rollSituation(box: Sandbox, situation: SituationId): Promise<RollSituation> {
  const roller = rollerOf(box);
  if (roller === 'ally') return allySituation(box, situation);
  const c = box.character;
  const { weapon, trait } = rollBasics(c, situation);
  const card = box.category === 'domain-cards' ? [`card:${box.entry.name}`] : [];
  const tags = situation === 'weaponDamage' ? ['damage', ...weapon?.damageType === 'magic' ? ['magicdamage'] : []]
    : situation === 'spellDamage' ? ['damage', 'spelldamage', ...card]
    : [situation === 'reaction' ? 'reaction' : 'action', `trait:${trait}`, ...situation === 'attack' ? ['attack'] : [],
      ...situation === 'spellcast' ? ['spellcast', ...card] : []];
  const rollSource = box.category === 'domain-cards' && (situation === 'spellcast' || situation === 'spellDamage') && box.own[0]
    ? v2RollSource(c, box.own[0].source) : undefined;
  const { roll, meta } = sheetRollEventFor(c, tags, weapon, rollSource, situation === 'weaponDamage' ? 'hope' : undefined);
  const ctx = sandboxContext(box);
  const views = await rollOptionViews(ctx, box.own.map(item => item.source), roll, meta, labelsOf(box));
  const withEntry = rollBonus(c, tags, weapon, true, { tags, ...rollSource && { rollSource } }).contributions;
  const without = new Set(rollBonus(box.without, tags, weapon && activeWeapons(box.without)[0], true, { tags }).contributions
    .map(part => `${part.label}|${part.expression}`));
  return { roll, meta, tags, ...weapon && { weapon }, ...trait && { trait }, ...rollSource && { rollSource }, views,
    passive: withEntry.filter(part => !without.has(`${part.label}|${part.expression}`)), roller };
}

/** The weapon and trait of a situation's roll by `c`. */
function rollBasics(c: CharacterSheet, situation: SituationId): { weapon?: Weapon; trait?: TraitName } {
  const weapon = situation === 'attack' || situation === 'weaponDamage' ? activeWeapons(c)[0] : undefined;
  const spellcast = c.traits.find(trait => trait.spellcast)?.name;
  const trait: TraitName | undefined = !DUALITY.has(situation) ? undefined
    : situation === 'attack' && weapon && TRAIT_ORDER.includes(weapon.trait) ? weapon.trait
    : situation === 'spellcast' ? spellcast ?? highestTrait(c) : highestTrait(c);
  return { ...weapon && { weapon }, ...trait && { trait } };
}

/**
 * The ally's roll of a situation. The ally's roll dialog shows only the ally's own options (the entry is on the sample's sheet),
 * so the entry offers nothing before it; its behaviours for other characters' rolls show on the roll in chat.
 */
function allySituation(box: Sandbox, situation: SituationId): RollSituation {
  const c = box.ally;
  const { weapon, trait } = rollBasics(c, situation);
  const tags = situation === 'weaponDamage' ? ['damage', ...weapon?.damageType === 'magic' ? ['magicdamage'] : []]
    : situation === 'spellDamage' ? ['damage', 'spelldamage']
    : [situation === 'reaction' ? 'reaction' : 'action', `trait:${trait}`, ...situation === 'attack' ? ['attack'] : [],
      ...situation === 'spellcast' ? ['spellcast'] : []];
  const { roll, meta } = sheetRollEventFor(c, tags, weapon, undefined, situation === 'weaponDamage' ? 'hope' : undefined);
  return { roll, meta, tags, ...weapon && { weapon }, ...trait && { trait }, views: [], passive: [], roller: 'ally' };
}

function sheetRollEventFor(c: CharacterSheet, tags: string[], weapon: Weapon | undefined, rollSource: RollSource | undefined,
  attackOutcome: 'hope' | undefined) {
  return sheetRollEvent(c, { tags, ...weapon && { weapon }, ...rollSource && { rollSource }, ...attackOutcome && { attackOutcome } });
}

/** The GM's picks of the roll options: which ones are ticked, and their inline amount and choices. */
export interface OptionPick { view: RollRuleView; checked: boolean; amount?: number; choices?: Record<string, string> }

/**
 * Makes the situation's roll with the picked options, as the roll dialog stages them: each selected (or automatic or required)
 * option runs in order from the state the previous one left, its roll changes are folded into the roll, and the roll is "posted"
 * as a chat card. The entry's automatic after-roll behaviours then run on it, as they do after a roll in play.
 */
export async function makeRoll(box: Sandbox, situation: RollSituation, picks: readonly OptionPick[], id: SituationId): Promise<RunResult> {
  const c = box.character;
  const env: RunEnv = { box, dice: new TestDice(box.settings.dice), trace: [], chat: [] };
  if (situation.roller === 'ally') return allyRoll(env, situation, id);
  env.trace.push({ text: words(TEST_WORDS.rolling, { situation: SITUATIONS[id] }), tone: 'info' });
  for (const part of situation.passive) env.trace.push({ text: words(TEST_WORDS.passivePart, { label: part.label, amount: part.expression }), tone: 'ok' });
  const base = sandboxContext(box);
  const snapshot = clone(base.state);
  let staged = base.state;
  const fold = emptyBeforeRollFold();
  const parts: RollContribution[] = [];
  const duality = DUALITY.has(id);
  for (const pick of picks) {
    const view = pick.view;
    const applies = view.activation === 'optional' ? pick.checked : true;
    if (!applies) { env.trace.push({ text: words(TEST_WORDS.optionOff, { name: view.name }), tone: 'info' }); continue; }
    if (view.blocker) { env.trace.push({ text: words(TEST_WORDS.optionBlocked, { name: view.name, reason: view.blocker }), tone: 'stop' }); continue; }
    const own = box.own.find(item => item.source.key === view.source.key)!;
    env.trace.push({ text: words(view.activation === 'optional' ? TEST_WORDS.optionOn : TEST_WORDS.optionAutomatic, { name: view.name }), tone: 'ok' });
    const inline = { amounts: new Map(view.amount ? [[view.amount.binding, pick.amount ?? view.amount.value]] : []),
      choices: new Map([...(view.choices ?? []).map(choice => [choice.binding, choice.value] as [string, string]),
        ...Object.entries(pick.choices ?? {})]) };
    const ctx = { ...sandboxContext(box, sandboxInteractions(env, view.name, inline), env.dice), state: clone(staged), rollSnapshot: snapshot };
    const condition = conditionTrace(ctx, own, view.rule, { roll: situation.roll });
    if (condition) env.trace.push(condition);
    const start = env.dice.rolled.length;
    const result = await runRule(ctx, own.source, view.rule.id, { roll: situation.roll });
    diceTrace(env.dice, start, env.trace);
    if (result.status !== 'completed') {
      env.trace.push(result.status === 'failed' ? failure(own, view.rule, result.diagnostics[0])
        : { text: result.status === 'skipped' ? TEST_WORDS.skipped : TEST_WORDS.cancelled, tone: 'stop' });
      return { status: result.status, trace: env.trace, chat: env.chat };
    }
    operationTrace(ctx, result.operations, env.trace);
    const labels = sourceLabels(c, own.source);
    const problem = foldBeforeRoll(fold, result.operations, view.name, duality);
    if (problem) {
      env.trace.push({ text: words(TEST_WORDS.blocked, { reason: problem }), tone: 'stop' });
      return { status: 'blocked', trace: env.trace, chat: env.chat };
    }
    const rollSource = v2RollSource(c, own.source);
    parts.push(...rollModifierParts(view, result.operations, labels).map(part => ({ ...part, ...rollSource && { rollSource } })));
    staged = result.state;
  }
  const bonus = rollBonus(c, situation.tags, situation.weapon, true, { tags: situation.tags, ...situation.rollSource && { rollSource: situation.rollSource } });
  let contributions: RollContribution[];
  if (duality) {
    const trait = (fold.trait && TRAIT_ORDER.find(name => name === fold.trait)) || situation.trait;
    contributions = [...dualityParts(c, trait, fold.hopeD20 ? 20 : 12, fold.fearD20 ? 20 : 12), ...bonus.contributions, ...parts];
  } else if (id === 'weaponDamage' && situation.weapon) {
    const pools = await passiveDamagePools(base, box.sources, situation.weapon.instanceId);
    contributions = [...damageContributions(c, situation.weapon, bonus, 0, pools.map(item => item.pool)), ...bonus.contributions, ...parts];
  } else {
    contributions = [...bonus.contributions, ...parts];
    env.trace.push({ text: TEST_WORDS.spellDamageBase, tone: 'info' });
  }
  if (!contributions.length) contributions = [{ label: SITUATIONS[id], expression: '0' }];
  const difficulty = duality ? fold.difficulty ?? difficultyOf(box.settings) : undefined;
  const start = env.dice.rolled.length;
  const message = rollCard(env, contributions, { kind: duality ? 'duality' : 'damage', source: situation.tags.join(','),
    ...difficulty !== undefined && { difficulty }, ...situation.weapon && { weapon: situation.weapon.name },
    ...situation.rollSource && { rollSource: situation.rollSource } });
  diceTrace(env.dice, start, env.trace);
  env.chat.push({ kind: 'roll', m: message });
  box.state = clone(staged);
  const posted = seenRoll(box, message);
  env.trace.push({ text: words(TEST_WORDS.rolled, { total: message.total }), tone: 'ok' });
  return finishRoll(env, posted);
}

/** The ally makes the situation's roll with its own sheet; the entry (on the sample's sheet) reacts to it in chat. */
async function allyRoll(env: RunEnv, situation: RollSituation, id: SituationId): Promise<RunResult> {
  const box = env.box;
  const ally = box.ally;
  env.trace.push({ text: words(TEST_WORDS.allyRolling, { ally: ally.name, name: box.character.name, situation: SITUATIONS[id] }), tone: 'info' });
  env.trace.push({ text: TEST_WORDS.allyOptions, tone: 'info' });
  const duality = DUALITY.has(id);
  const bonus = rollBonus(ally, situation.tags, situation.weapon, true, { tags: situation.tags });
  let contributions: RollContribution[] = duality ? [...dualityParts(ally, situation.trait), ...bonus.contributions]
    : id === 'weaponDamage' && situation.weapon ? [...damageContributions(ally, situation.weapon, bonus), ...bonus.contributions]
    : bonus.contributions;
  if (!contributions.length) contributions = [{ label: SITUATIONS[id], expression: '0' }];
  const difficulty = duality ? difficultyOf(box.settings) : undefined;
  const identity = allyIdentity(situation.weapon);
  const start = env.dice.rolled.length;
  const message = rollCard(env, contributions, { kind: duality ? 'duality' : 'damage', source: situation.tags.join(','),
    ...difficulty !== undefined && { difficulty }, ...situation.weapon && { weapon: situation.weapon.name }, ...allySender(box),
    ...identity && { rollIdentity: identity } });
  diceTrace(env.dice, start, env.trace);
  env.chat.push({ kind: 'roll', m: message });
  env.trace.push({ text: words(TEST_WORDS.rolled, { total: message.total }), tone: 'ok' });
  return finishRoll(env, seenRoll(box, message));
}

/** After a roll is in chat: the entry's automatic after-roll behaviours run, and the trace says what its chat card offers and why. */
async function finishRoll(env: RunEnv, posted: PostedRoll | undefined): Promise<RunResult> {
  if (posted) {
    await automaticAfterRoll(env, posted);
    const update = env.rollUpdate;
    if (update) {
      env.chat = env.chat.map(entry => entry.kind === 'roll' && entry.m.id === update.id ? { kind: 'roll', m: update } : entry);
      posted = env.posted ?? posted;
      env.rollUpdate = undefined;
    }
    env.trace.push(...await afterRollReasons(env.box, posted));
  }
  env.trace.push({ text: TEST_WORDS.finished, tone: 'ok' });
  return { status: 'completed', trace: env.trace, chat: env.chat, ...posted && { posted } };
}

/** The entry's after-roll behaviours for a roll in chat, as its chat card offers them (automatic ones run by themselves). */
export async function afterRollViews(box: Sandbox, posted: PostedRoll): Promise<RollRuleView[]> {
  return rollTriggerViews(sandboxContext(box), box.own.map(item => item.source), posted.roll, posted.meta, labelsOf(box));
}

/** Whether a roll in chat was made by the ally (not the sample holding the entry). */
export const allyRolled = (posted: PostedRoll): boolean => posted.message.actorId === SAMPLE_IDS.ally;

/**
 * Why each optional after-roll behaviour of the entry is, or is not, a button on the roll in chat, in plain words: offered (on an
 * ally's roll: and where it shows in play), shown but blocked, or not offered because of the kind of roll, who made it, which part
 * of its condition does not hold, or its uses. The chat card itself only shows the buttons, as in play.
 */
export async function afterRollReasons(box: Sandbox, posted: PostedRoll): Promise<TraceEntry[]> {
  const ctx = sandboxContext(box);
  const views = await afterRollViews(box, posted);
  const out: TraceEntry[] = [];
  const holder = box.character.name;
  const allyRoll = allyRolled(posted);
  const roller = allyRoll ? box.ally.name : holder;
  for (const own of box.own) own.source.automation.rules.forEach((rule, i) => {
    const trigger = rule.trigger;
    if (trigger.type !== 'roll' || trigger.phase !== 'after' || trigger.activation === 'automatic' || isRollRewardRule(rule)) return;
    if (rule.presentation?.hidden) return;
    const name = ruleText(rule, 'label');
    const place = { source: own.pointer, rule: `${own.pointer}/rules/${i}` };
    const view = views.find(item => item.source.key === own.source.key && item.rule.id === rule.id);
    if (view) {
      out.push(view.blocker ? { text: words(TEST_WORDS.afterBlocked, { name, reason: view.blocker }), tone: 'stop', place }
        : { text: allyRoll ? words(TEST_WORDS.afterOfferedAlly, { name, holder, ally: box.ally.name }) : words(TEST_WORDS.afterOffered, { name }),
          tone: 'ok', place });
      return;
    }
    const when = summarizeRule(rule, { names: summaryNames(own.source.automation) }).when;
    const audience = trigger.audience ?? 'self';
    if (!rollMatches({ ...trigger, audience: 'any', scope: 'any' }, posted.roll, posted.meta, ctx.actor, own.source.key)
      || !rollMatches({ ...trigger, audience: 'any' }, posted.roll, posted.meta, ctx.actor, own.source.key)) {
      out.push({ text: words(TEST_WORDS.notOfferedKind, { name, when }), tone: 'info', place });
      return;
    }
    if (!rollMatches(trigger, posted.roll, posted.meta, ctx.actor, own.source.key)) {
      // With both kinds of behaviours, "Who rolls" picks the other roller.
      const hint = !(box.audiences.others && box.audiences.own) ? ''
        : audience === 'self' ? words(TEST_WORDS.notOfferedPickSelf, { name: words(TEST_WORDS.rollerSelf, { name: holder }) })
        : words(TEST_WORDS.notOfferedPickAlly, { ally: words(TEST_WORDS.rollerAlly, { name: box.ally.name }) });
      out.push({ text: words(TEST_WORDS.notOfferedRoller, { name, when, roller }) + hint, tone: 'stop', place });
      return;
    }
    const failed = conditionParts(ctx, own, rule, { roll: posted.roll });
    if (failed.length) {
      out.push(...failed.map((part): TraceEntry => ({ text: words(part.error ? TEST_WORDS.notOfferedConditionError : TEST_WORDS.notOfferedCondition,
        { name, condition: part.text }), tone: 'stop', place, ...part.technical && { technical: part.technical } })));
      return;
    }
    const use = rule.steps.find(step => step.type === 'use') as { counter?: string } | undefined;
    const uses = use?.counter ? counterUses(ctx, own.source, use.counter) : undefined;
    out.push({ text: words(uses?.ok && uses.used >= uses.max ? TEST_WORDS.notOfferedUsedUp : TEST_WORDS.notOfferedNothing, { name }),
      tone: 'stop', place });
  });
  return out;
}

/**
 * The parts of a rule's condition that do not hold, in plain words (CE2): each part of an "all of" condition on its own, else the
 * whole condition. A part the game cannot evaluate is listed with `error`.
 */
function conditionParts(ctx: RuntimeContext, own: OwnSource, rule: Rule, event: Record<string, unknown>):
  Array<{ text: string; error?: true; technical?: string }> {
  if (rule.condition === undefined) return [];
  const whole = ruleCondition(ctx, own.source, rule, event);
  if (whole.ok && whole.value) return [];
  const formula = parseCondition(rule.condition);
  const parts = formula.pattern.kind === 'all' && !formula.pattern.wrap
    ? formula.pattern.items.map(item => buildCondition({ pattern: item, form: formula.form === 'plain' ? 'expr' : formula.form }))
    : [rule.condition];
  const failed: Array<{ text: string; error?: true; technical?: string }> = [];
  for (const condition of parts) {
    const part = { ...rule, condition } as Rule;
    const result = ruleCondition(ctx, own.source, part, event);
    if (result.ok && result.value) continue;
    const text = summarizeRuleCondition(own, part);
    failed.push(result.ok ? { text } : { text, error: true, technical: result.diagnostic.message });
  }
  if (failed.length) return failed;
  // The parts hold one by one but not together (should not happen): the whole condition.
  return [{ text: summarizeRuleCondition(own, rule),
    ...!whole.ok && { error: true as const, technical: whole.diagnostic.message } }];
}

async function automaticAfterRoll(env: RunEnv, posted: PostedRoll): Promise<void> {
  for (const view of await afterRollViews(env.box, posted)) {
    if (view.activation !== 'automatic' || view.blocker) continue;
    const own = env.box.own.find(item => item.source.key === view.source.key)!;
    env.trace.push({ text: words(TEST_WORDS.afterAutomatic, { name: view.name }), tone: 'ok' });
    const ctx = sandboxContext(env.box, sandboxInteractions(env, view.name), env.dice);
    await finishRun(env, ctx, own, view.rule, { roll: posted.roll }, posted);
  }
}

/** Presses an after-roll button of the entry on the roll in chat. */
export async function runAfterRoll(box: Sandbox, posted: PostedRoll, view: RollRuleView): Promise<RunResult> {
  const env: RunEnv = { box, dice: new TestDice(box.settings.dice), trace: [], chat: [] };
  const own = box.own.find(item => item.source.key === view.source.key);
  if (!own) return { status: 'failed', trace: [{ text: TEST_WORDS.changed, tone: 'stop' }], chat: [] };
  env.rollTitle = ruleRollTitle(own.source, view.rule, sourceLabels(box.character, own.source));
  env.rollSource = v2RollSource(box.character, own.source);
  env.trace.push({ text: words(TEST_WORDS.pressed, { label: view.name }), tone: 'info' });
  const ctx = sandboxContext(box, sandboxInteractions(env, view.name), env.dice);
  return finishRun(env, ctx, own, view.rule, { roll: posted.roll }, posted);
}

